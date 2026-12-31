#!/usr/bin/env python3
"""End-to-end check of the running Docker Compose stack, optionally under chaos.

    python3 scripts/e2e.py --payments 400 --chaos

1. Opens wallets in USD and EUR and funds them through the ledger API.
2. Submits payments concurrently (same- and cross-currency, some deliberately unaffordable),
   and re-submits a share of them with the same idempotency key, as a client retrying would.
3. With --chaos, meanwhile kills and restarts the payments and ledger containers, pauses FX
   and restarts Kafka Connect.
4. Waits until every payment is terminal, then checks, to the cent:
     * every wallet = opening balance - completed payments sent + completed payments received;
     * no funds are left reserved by holds;
     * the ledger's own audit is balanced with zero drift;
     * the reconciler, which rebuilt the books from Kafka alone, agrees with the ledger;
     * nothing ended in MANUAL_REVIEW.

Standard library only. Writes a JSON summary to --out.
"""
import argparse
import concurrent.futures
import json
import random
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

LEDGER = "http://localhost:8081"
PAYMENTS = "http://localhost:8083"
RECONCILER = "http://localhost:8084"


def call(method, url, body=None, headers=None, timeout=10):
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as res:
            text = res.read().decode()
            return res.status, (json.loads(text) if text else None)
    except urllib.error.HTTPError as e:
        text = e.read().decode()
        try:
            return e.code, json.loads(text)
        except ValueError:
            return e.code, {"raw": text}


def retrying(fn, attempts=60, delay=1.0):
    """Clients retry through outages; with idempotency keys that is always safe."""
    last = None
    for _ in range(attempts):
        try:
            status, body = fn()
            if status < 500:
                return status, body
            last = (status, body)
        except (urllib.error.URLError, ConnectionError, TimeoutError, OSError) as e:
            last = e
        time.sleep(delay)
    raise RuntimeError(f"gave up after {attempts} attempts: {last}")


def wait_ready(url, timeout=180):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            status, _ = call("GET", url + "/actuator/health/readiness", timeout=3)
            if status == 200:
                return
        except Exception:
            pass
        time.sleep(1)
    raise RuntimeError(f"{url} not ready")


def open_account(owner, currency, kind="LIABILITY", policy="NON_NEGATIVE"):
    account_id = str(uuid.uuid4())
    status, body = retrying(lambda: call("POST", LEDGER + "/v1/accounts", {
        "id": account_id, "ownerRef": owner, "currency": currency, "kind": kind, "policy": policy}))
    if status not in (201, 409):
        raise RuntimeError(f"open account failed: {status} {body}")
    return account_id


def fund(inflow, wallet, amount, currency):
    status, body = retrying(lambda: call("POST", LEDGER + "/v1/transfers", {
        "from": inflow, "to": wallet, "amount": {"value": amount, "currency": currency}, "description": "e2e funding"},
        {"Idempotency-Key": "fund-" + wallet, "X-Client-Id": "e2e"}))
    if status not in (200, 201):
        raise RuntimeError(f"funding failed: {status} {body}")


def balance(account):
    _, body = retrying(lambda: call("GET", f"{LEDGER}/v1/accounts/{account}/balance"))
    return body


def to_minor(value, currency):
    scale = 0 if currency == "JPY" else 2
    whole, _, frac = value.partition(".")
    return int(whole) * 10 ** scale + (int(frac.ljust(scale, "0")) if scale else 0)


class Chaos(threading.Thread):
    """Kills, pauses and restarts containers (Docker Compose) or pods (Kubernetes) mid-flight."""

    ACTIONS = [
        ("kill -s KILL payments, then start", ["kill", "-s", "KILL", "payments"], ["start", "payments"]),
        ("kill -s KILL ledger, then start", ["kill", "-s", "KILL", "ledger"], ["start", "ledger"]),
        ("pause fx", ["pause", "fx"], ["unpause", "fx"]),
        ("restart connect (Debezium)", ["restart", "connect"], None),
        ("restart reconciler", ["restart", "reconciler"], None),
    ]

    K8S_ACTIONS = [
        ("force-delete a payments pod", "payments", "kill"),
        ("force-delete a ledger pod", "ledger", "kill"),
        ("force-delete the fx pod", "fx", "kill"),
        ("rolling restart of ledger", "ledger", "rollout"),
        ("rolling restart of payments", "payments", "rollout"),
        ("delete the Debezium connect pod", "connect", "kill"),
        ("delete the reconciler pod", "reconciler", "kill"),
    ]

    def __init__(self, project, backend="compose"):
        super().__init__(daemon=True)
        self.project = project
        self.backend = backend
        self.stop = threading.Event()
        self.log = []

    def docker(self, args):
        subprocess.run(["docker", "compose", "-p", self.project] + args, check=False,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def kubectl(self, args):
        subprocess.run(["kubectl"] + args, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def k8s(self, rnd, app, how):
        if how == "rollout":
            self.kubectl(["rollout", "restart", f"deployment/ledgerline-{app}"])
            return
        pods = subprocess.run(["kubectl", "get", "pods", "-l", f"app.kubernetes.io/name={app}", "-o", "name"],
                              capture_output=True, text=True).stdout.split()
        if pods:
            self.kubectl(["delete", rnd.choice(pods), "--grace-period=0", "--force", "--wait=false"])

    def run(self):
        rnd = random.Random(7)
        while not self.stop.wait(rnd.uniform(3, 6)):
            if self.backend == "k8s":
                name, app, how = rnd.choice(self.K8S_ACTIONS)
                self.log.append({"at": round(time.time(), 1), "action": name})
                print(f"  chaos: {name}", flush=True)
                self.k8s(rnd, app, how)
                continue
            name, first, then = rnd.choice(self.ACTIONS)
            self.log.append({"at": round(time.time(), 1), "action": name})
            print(f"  chaos: {name}", flush=True)
            self.docker(first)
            if then:
                time.sleep(rnd.uniform(1.5, 4))
                self.docker(then)


def positive_int(text):
    """argparse type for counts: a zero or negative value would seed nothing or start no workers."""
    value = int(text)
    if value < 1:
        raise argparse.ArgumentTypeError(f"must be at least 1, got {value}")
    return value


def non_negative_float(text):
    value = float(text)
    if not value >= 0:  # also refuses nan
        raise argparse.ArgumentTypeError(f"must be zero or more, got {text}")
    return value


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--payments", type=positive_int, default=300)
    ap.add_argument("--wallets", type=positive_int, default=12)
    ap.add_argument("--concurrency", type=positive_int, default=16)
    ap.add_argument("--duration", type=non_negative_float, default=0,
                    help="spread submissions over this many seconds, so chaos hits payments throughout")
    ap.add_argument("--chaos", action="store_true")
    ap.add_argument("--project", default="ledgerline")
    ap.add_argument("--backend", choices=["compose", "k8s"], default="compose")
    ap.add_argument("--out", default="e2e-summary.json")
    args = ap.parse_args()

    for url in (LEDGER, PAYMENTS, RECONCILER):
        wait_ready(url)

    run = uuid.uuid4().hex[:8]
    inflow = {c: open_account(f"inflow-{c}-{run}", c, "ASSET", "UNBOUNDED") for c in ("USD", "EUR")}
    wallets = {"USD": [], "EUR": []}
    opening = {}
    for c in ("USD", "EUR"):
        for i in range(args.wallets):
            w = open_account(f"{c}-{i}-{run}", c)
            fund(inflow[c], w, "1000.00", c)
            wallets[c].append(w)
            opening[w] = to_minor("1000.00", c)
    print(f"seeded {2 * args.wallets} wallets")

    rnd = random.Random(42)
    plan = []
    for i in range(args.payments):
        src, dst = rnd.choice(["USD", "EUR"]), rnd.choice(["USD", "EUR"])
        payer, payee = rnd.choice(wallets[src]), rnd.choice(wallets[dst])
        if payer == payee:
            continue
        cents = rnd.randint(100, 30000) if rnd.random() > 0.05 else 5_000_000  # ~5% cannot be afforded
        plan.append({"key": f"e2e-{run}-{i}", "payer": payer, "payee": payee,
                     "amount": {"value": f"{cents // 100}.{cents % 100:02d}", "currency": src}, "targetCurrency": dst})

    chaos = Chaos(args.project, args.backend) if args.chaos else None
    if chaos:
        chaos.start()

    started = time.time()
    ids = {}

    def submit(p, delay=0.0):
        if delay:
            time.sleep(max(0.0, started + delay - time.time()))
        status, body = retrying(lambda: call("POST", PAYMENTS + "/v1/payments",
                                             {k: v for k, v in p.items() if k != "key"},
                                             {"Idempotency-Key": p["key"], "X-Client-Id": "e2e"}, timeout=15))
        if status not in (200, 201, 202):
            raise RuntimeError(f"payment rejected: {status} {body}")
        return p["key"], body["id"]

    with concurrent.futures.ThreadPoolExecutor(args.concurrency) as pool:
        step = args.duration / max(1, len(plan))
        futures = [pool.submit(submit, p, i * step) for i, p in enumerate(plan)]
        # Client retries of the same request with the same key, a little after the original.
        futures += [pool.submit(submit, p, plan.index(p) * step + 0.5) for p in rnd.sample(plan, k=len(plan) // 5)]
        for f in concurrent.futures.as_completed(futures):
            key, pid = f.result()
            if key in ids and ids[key] != pid:
                raise RuntimeError(f"retry of {key} created a second payment")
            ids[key] = pid
    submit_seconds = time.time() - started
    print(f"submitted {len(plan)} payments (+{len(plan) // 5} retries) in {submit_seconds:.1f}s")

    if chaos:
        time.sleep(5)
        chaos.stop.set()
        chaos.join()
        for svc in (("payments", "ledger", "fx") if args.backend == "compose" else ()):
            subprocess.run(["docker", "compose", "-p", args.project, "start", svc], check=False, stdout=subprocess.DEVNULL)
            subprocess.run(["docker", "compose", "-p", args.project, "unpause", svc], check=False,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        for url in (LEDGER, PAYMENTS):
            wait_ready(url)

    final = {}
    deadline = time.time() + 300
    pending = set(ids.values())
    while pending and time.time() < deadline:
        for pid in list(pending):
            _, body = retrying(lambda: call("GET", f"{PAYMENTS}/v1/payments/{pid}"))
            if body["state"] in ("COMPLETED", "FAILED", "MANUAL_REVIEW"):
                final[pid] = body
                pending.discard(pid)
        if pending:
            time.sleep(2)
    if pending:
        raise SystemExit(f"FAIL: {len(pending)} payments never finished")
    settle_seconds = time.time() - started

    problems = []
    states = {}
    for body in final.values():
        states[body["state"]] = states.get(body["state"], 0) + 1
    if states.get("MANUAL_REVIEW"):
        problems.append(f"{states['MANUAL_REVIEW']} payments need manual review")

    expected = dict(opening)
    for body in final.values():
        if body["state"] == "COMPLETED":
            expected[body["payer"]] -= to_minor(body["amount"]["value"], body["amount"]["currency"])
            expected[body["payee"]] += to_minor(body["converted"]["value"], body["converted"]["currency"])
    for wallet, want in expected.items():
        b = balance(wallet)
        got = to_minor(b["posted"]["value"], b["posted"]["currency"])
        if got != want:
            problems.append(f"wallet {wallet}: balance {got} != expected {want}")
        if to_minor(b["held"]["value"], b["held"]["currency"]) != 0:
            problems.append(f"wallet {wallet}: funds still held")

    _, audit = retrying(lambda: call("GET", LEDGER + "/v1/audit"))
    if not audit["balanced"]:
        problems.append(f"ledger audit not balanced: {audit}")

    comparison = None
    for _ in range(90):  # the stream may lag a few seconds behind, especially after a connector restart
        status, comparison = call("GET", RECONCILER + "/v1/reconciliation/compare")
        if status == 200 and comparison["matches"]:
            break
        time.sleep(2)
    if not comparison or not comparison.get("matches"):
        problems.append(f"reconciler disagrees with ledger: {comparison}")

    summary = {
        "payments": len(plan),
        "client_retries": len(plan) // 5,
        "states": states,
        "chaos_events": chaos.log if chaos else [],
        "submit_seconds": round(submit_seconds, 1),
        "settle_seconds": round(settle_seconds, 1),
        "wallets_checked": len(expected),
        "ledger_audit_balanced": audit["balanced"],
        "reconciler": {k: comparison["stream"][k] for k in ("entries", "duplicatesDropped", "anomalies")} if comparison else None,
        "problems": problems,
    }
    with open(args.out, "w") as f:
        json.dump(summary, f, indent=2)
    print(json.dumps(summary, indent=2))
    if problems:
        sys.exit("FAIL")
    print("PASS: every wallet balances to the cent")


if __name__ == "__main__":
    main()
