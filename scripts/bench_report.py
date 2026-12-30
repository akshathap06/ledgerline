#!/usr/bin/env python3
"""Turns a k6 summary export and an e2e chaos summary into a Markdown table.

    python3 scripts/bench_report.py loadtest/out/k6-summary.json results-chaos.json
"""
import json
import os
import platform
import sys


def flow_metrics(summary, flow):
    metrics = summary["metrics"]
    duration = metrics.get(f"http_req_duration{{flow:{flow}}}") or {}
    reqs = metrics.get(f"http_reqs{{flow:{flow}}}") or {}
    checks = metrics.get(f"checks{{flow:{flow}}}") or {}
    return {
        "count": reqs.get("count"),
        "rate": reqs.get("rate"),
        "p50": duration.get("med"),
        "p95": duration.get("p(95)"),
        "p99": duration.get("p(99)"),
        "ok": checks.get("value"),
    }


def fmt(value, spec, suffix=""):
    """Formats a metric, or returns an en dash when k6 did not export it (e.g. a trimmed summaryTrendStats)."""
    return "\u2013" if value is None else f"{value:{spec}}{suffix}"


def main():
    if len(sys.argv) < 2:
        sys.exit(f"usage: {sys.argv[0]} K6_SUMMARY_JSON [CHAOS_SUMMARY_JSON]")
    with open(sys.argv[1]) as f:
        k6 = json.load(f)
    if "metrics" not in k6:
        sys.exit(f"{sys.argv[1]}: no 'metrics' object; pass the file k6 writes with --summary-export")
    print("## Ledgerline benchmark\n")
    print(f"Runner: {platform.system()} {platform.machine()}, {os.cpu_count()} vCPU (GitHub-hosted). "
          "Everything (Postgres, Kafka, Debezium, 4 services, k6) shares this one machine.\n")
    print("| Flow | Requests | Throughput | p50 | p95 | p99 | Success |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    rows = 0
    for flow, label in (("transfer", "Ledger transfer"), ("payment", "Payment saga (end to end)")):
        m = flow_metrics(k6, flow)
        if m["count"] is None:
            continue
        rows += 1
        ok = None if m["ok"] is None else 100 * m["ok"]
        print(f"| {label} | {m['count']:,} | {fmt(m['rate'], '.0f', '/s')} | {fmt(m['p50'], '.1f', ' ms')} | "
              f"{fmt(m['p95'], '.1f', ' ms')} | {fmt(m['p99'], '.1f', ' ms')} | {fmt(ok, '.2f', '%')} |")
    if rows == 0:
        print("\n_No `flow:transfer` or `flow:payment` metrics in the summary; "
              "check the k6 thresholds still reference both tagged flows._")
    if len(sys.argv) > 2 and not os.path.exists(sys.argv[2]):
        # Say so instead of silently dropping the section: a missing file usually means the chaos run died early.
        print(f"{sys.argv[2]}: chaos summary not found; skipping the chaos section", file=sys.stderr)
        print(f"\n_No chaos summary at `{sys.argv[2]}`; the chaos run may have failed before writing it._")
    elif len(sys.argv) > 2:
        with open(sys.argv[2]) as f:
            chaos = json.load(f)
        print("\n## Chaos run\n")
        print(f"- {chaos['payments']} payments + {chaos['client_retries']} client retries, "
              f"{len(chaos['chaos_events'])} injected failures (container kills, pauses, restarts)")
        print(f"- Final states: {chaos['states']}")
        print(f"- Wallets checked to the cent: {chaos['wallets_checked']}; problems: {len(chaos['problems'])}")
        if chaos.get("reconciler"):
            r = chaos["reconciler"]
            print(f"- Reconciler: {r['entries']} entries, {r['duplicatesDropped']} redelivered duplicates dropped, "
                  f"{r['anomalies']} anomalies")


if __name__ == "__main__":
    main()
