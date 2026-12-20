#!/usr/bin/env python3
"""
Builds the comparison charts for deliverable E from the raw measurements
written by loadtest.py.  Requires matplotlib (see performance/requirements.txt).

  python3 performance/make_charts.py --data deliverbals/evidence/performance
"""
import argparse
import csv
import gzip
import os
from collections import defaultdict

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

# Reference palette (dataviz skill), light mode, slots 1-2 in fixed order.
SERIES_1, SERIES_2 = "#257de0", "#f47230"
TEXT, TEXT_2, GRID, SURFACE = "#191919", "#666666", "#e6e6e6", "#ffffff"


def pct(values, p):
    s = sorted(values)
    k = (len(s) - 1) * p / 100.0
    f, c = int(k), min(int(k) + 1, len(s) - 1)
    return s[f] + (s[c] - s[f]) * (k - f)


def load(path):
    with gzip.open(path, "rt", newline="") as f:
        rows = list(csv.DictReader(f))
    for r in rows:
        r["level"], r["status"] = int(r["level"]), int(r["status"])
        r["latency_ms"], r["t_offset_s"] = float(r["latency_ms"]), float(r["t_offset_s"])
    return rows


def style(ax, title, xlabel, ylabel):
    ax.set_facecolor(SURFACE)
    ax.set_title(title, loc="left", fontsize=11, color=TEXT, pad=10)
    ax.set_xlabel(xlabel, color=TEXT_2, fontsize=9)
    ax.set_ylabel(ylabel, color=TEXT_2, fontsize=9)
    ax.grid(axis="y", color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)
    for side in ("top", "right"):
        ax.spines[side].set_visible(False)
    for side in ("left", "bottom"):
        ax.spines[side].set_color(GRID)
    ax.tick_params(colors=TEXT_2, labelsize=8)


def line(ax, xs, ys, color, label, fmt):
    ax.plot(xs, ys, color=color, linewidth=2, marker="o", markersize=5,
            markeredgecolor=SURFACE, markeredgewidth=1.5, label=label)
    ax.annotate(fmt(ys[-1]), (xs[-1], ys[-1]), xytext=(6, 0), textcoords="offset points",
                va="center", fontsize=8, color=TEXT)


def per_level(rows, workload):
    by = defaultdict(list)
    for r in rows:
        if r["workload"] == workload:
            by[r["level"]].append(r)
    levels = sorted(by)
    rps, p50, p95 = [], [], []
    for lv in levels:
        rs = by[lv]
        span = max(r["t_offset_s"] for r in rs) - min(r["t_offset_s"] for r in rs)
        rps.append(len(rs) / span)
        lat = [r["latency_ms"] for r in rs]
        p50.append(pct(lat, 50))
        p95.append(pct(lat, 95))
    return levels, rps, p50, p95


def concurrency_figure(rows, out):
    fig, axes = plt.subplots(2, 2, figsize=(11, 7.5), facecolor=SURFACE)
    for col, (wl, name) in enumerate([("W1_api_mix", "W1 — conversation CRUD mix"),
                                      ("W2_login", "W2 — login (BCrypt)")]):
        lv, rps, p50, p95 = per_level(rows, wl)
        ax = axes[0][col]
        style(ax, f"{name}: throughput", "concurrent virtual users", "requests / second")
        line(ax, lv, rps, SERIES_1, "throughput", lambda v: f"{v:,.0f} req/s")
        ax.set_xticks(lv)
        ax.set_ylim(bottom=0)
        if wl == "W1_api_mix":
            ax.annotate("25→50 VUs: plateau is the single-process\nload generator (1 core), not the server\n(see performance-testing.md §5.1)",
                        (lv[-1], rps[-1]), xytext=(-8, -58), textcoords="offset points", ha="right",
                        fontsize=7.5, color=TEXT_2)
        ax = axes[1][col]
        style(ax, f"{name}: latency", "concurrent virtual users", "latency (ms)")
        line(ax, lv, p50, SERIES_1, "p50", lambda v: f"p50 {v:,.1f} ms")
        line(ax, lv, p95, SERIES_2, "p95", lambda v: f"p95 {v:,.1f} ms")
        ax.set_xticks(lv)
        ax.set_ylim(bottom=0)
        ax.legend(frameon=False, fontsize=8, labelcolor=TEXT, loc="upper left")
    fig.suptitle("RAG Hub — throughput and latency vs. concurrency (own execution, single host)",
                 x=0.01, ha="left", fontsize=12, color=TEXT)
    fig.tight_layout(rect=(0, 0, 1, 0.96))
    fig.savefig(out, dpi=150)
    plt.close(fig)


def pagination_figure(rows, out):
    fig, axes = plt.subplots(1, 2, figsize=(11, 4.2), facecolor=SURFACE, sharey=True)
    for ax, page in zip(axes, ["first page", "deep page (cursor at middle)"]):
        style(ax, f"Cursor pagination, limit=20 — {page}", "messages in conversation (log scale)",
              "median latency (ms)")
        for variant, color in [("with index", SERIES_1), ("without index", SERIES_2)]:
            by = defaultdict(list)
            for r in rows:
                if r["workload"] == "W3_pagination" and r["variant"] == f"{variant} | {page}":
                    by[r["level"]].append(r["latency_ms"])
            xs = sorted(by)
            line(ax, xs, [pct(by[x], 50) for x in xs], color, variant, lambda v: f"{v:,.1f} ms")
        ax.set_xscale("log")
        ax.set_xticks(xs)
        ax.set_xticklabels([f"{x:,}" for x in xs])
        ax.set_ylim(bottom=0)
        ax.legend(frameon=False, fontsize=8, labelcolor=TEXT, loc="upper left")
    fig.suptitle("Effect of idx_messages_conversation_created on GET /conversations/{id}/messages",
                 x=0.01, ha="left", fontsize=12, color=TEXT)
    fig.tight_layout(rect=(0, 0, 1, 0.93))
    fig.savefig(out, dpi=150)
    plt.close(fig)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="deliverbals/evidence/performance")
    args = ap.parse_args()
    rows = load(os.path.join(args.data, "raw_requests.csv.gz"))
    concurrency_figure(rows, os.path.join(args.data, "chart_concurrency.png"))
    pagination_figure(rows, os.path.join(args.data, "chart_pagination_index.png"))
    print("charts written to", args.data)


if __name__ == "__main__":
    main()
