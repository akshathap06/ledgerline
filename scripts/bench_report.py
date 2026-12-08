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


def main():
    k6 = json.load(open(sys.argv[1]))
    print("## Ledgerline benchmark\n")
    print(f"Runner: {platform.system()} {platform.machine()}, {os.cpu_count()} vCPU (GitHub-hosted). "
          "Everything (Postgres, Kafka, Debezium, 4 services, k6) shares this one machine.\n")
    print("| Flow | Requests | Throughput | p50 | p95 | p99 | Success |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    for flow, label in (("transfer", "Ledger transfer"), ("payment", "Payment saga (end to end)")):
        m = flow_metrics(k6, flow)
        if m["count"] is None:
            continue
        print(f"| {label} | {m['count']:,} | {m['rate']:.0f}/s | {m['p50']:.1f} ms | {m['p95']:.1f} ms | "
              f"{m['p99']:.1f} ms | {100 * (m['ok'] or 0):.2f}% |")
    if len(sys.argv) > 2 and os.path.exists(sys.argv[2]):
        chaos = json.load(open(sys.argv[2]))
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
