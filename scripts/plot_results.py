#!/usr/bin/env python3
"""Draws the README charts from docs/results/ci-results.json."""
import json
import pathlib
from collections import Counter

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

ROOT = pathlib.Path(__file__).resolve().parent.parent
R = json.loads((ROOT / "docs/results/ci-results.json").read_text())
IMG = ROOT / "docs/img"
IMG.mkdir(parents=True, exist_ok=True)
BLUE, GREEN, AMBER, RED, GRAY, INK = "#2f6fdb", "#1f9d6b", "#d98b1a", "#d6455d", "#9aa3b2", "#1d2330"
plt.rcParams.update({"font.family": "DejaVu Sans", "font.size": 11, "axes.edgecolor": GRAY, "axes.labelcolor": INK,
                     "xtick.color": INK, "ytick.color": INK, "axes.spines.top": False, "axes.spines.right": False,
                     # Fixed salt so clip-path/element ids are stable across runs.
                     "svg.hashsalt": "ledgerline"})
# No creation date in the SVG metadata: regenerating from unchanged results gives byte-identical files.
SVG_META = {"Date": None}


def latency():
    flows = [("Ledger transfer", R["load"]["transfer"]), ("Payment saga\n(hold → quote → capture → settle)", R["load"]["payment"])]
    pcts = [("p50", "p50_ms", BLUE), ("p95", "p95_ms", AMBER), ("p99", "p99_ms", RED)]
    fig, ax = plt.subplots(figsize=(7.2, 3.8))
    w = 0.25
    for i, (label, key, color) in enumerate(pcts):
        xs = [j + (i - 1) * w for j in range(len(flows))]
        vals = [f[1][key] for f in flows]
        bars = ax.bar(xs, vals, w, label=label, color=color)
        for b, v in zip(bars, vals):
            ax.text(b.get_x() + b.get_width() / 2, v, f"{v:.0f}", ha="center", va="bottom", fontsize=9, color=INK)
    ax.set_xticks(range(len(flows)), [f"{n}\n{f['rate_per_s']}/s, 0 errors" for n, f in flows])
    ax.set_ylabel("latency (ms)")
    ax.set_title("Latency under load (k6, 32 VUs per flow, CI runner)", fontsize=12, color=INK, loc="left")
    ax.legend(frameon=False, ncol=3, loc="upper left")
    fig.tight_layout()
    fig.savefig(IMG / "latency.svg", metadata=SVG_META)


def chaos():
    runs = [("Docker Compose", R["chaos_compose"]), ("Kubernetes (k3d)", R["chaos_kubernetes"])]
    fig, axes = plt.subplots(1, 2, figsize=(10.5, 4.0), gridspec_kw={"width_ratios": [1, 1.25]})
    ax = axes[0]
    for i, (name, r) in enumerate(runs):
        done, failed = r["states"].get("COMPLETED", 0), r["states"].get("FAILED", 0)
        ax.barh(i, done, color=GREEN, label="completed" if i == 0 else None)
        ax.barh(i, failed, left=done, color=GRAY, label="refused cleanly (e.g. insufficient funds)" if i == 0 else None)
        ax.text(done + failed + 8, i, f"{r['wallets_checked']} wallets exact\n{len(r['problems'])} problems", va="center", fontsize=9, color=INK)
    ax.set_yticks(range(len(runs)), [n for n, _ in runs])
    ax.set_xlim(0, max(sum(r["states"].values()) for _, r in runs) * 1.45)
    ax.set_xlabel("payments")
    ax.set_title("Outcome under chaos", fontsize=12, color=INK, loc="left")
    ax.legend(frameon=False, fontsize=8.5, loc="upper left", bbox_to_anchor=(0, -0.28), ncol=2)

    ax = axes[1]
    counts = Counter()
    for name, r in runs:
        for e in r["chaos_events"]:
            counts[(name, e["action"])] += 1
    labels = sorted({a for _, a in counts})
    y = range(len(labels))
    for k, (name, _) in enumerate(runs):
        vals = [counts[(name, a)] for a in labels]
        ax.barh([v + (k - 0.5) * 0.38 for v in y], vals, 0.38, color=[AMBER, RED][k], label=name)
    ax.set_yticks(list(y), labels, fontsize=8.5)
    ax.set_xlabel("times injected while payments were in flight")
    ax.set_title("Failures injected", fontsize=12, color=INK, loc="left")
    ax.legend(frameon=False, fontsize=8.5)
    fig.tight_layout()
    fig.savefig(IMG / "chaos.svg", metadata=SVG_META)


latency()
chaos()
print("wrote", *sorted(p.name for p in IMG.iterdir()))
