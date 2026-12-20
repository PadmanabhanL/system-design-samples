#!/usr/bin/env python3
"""
Analyse results/benchmark_results.xlsx (single-node ingest, 1M records) and draw charts.

The workbook has one sheet per database; every row is the harness's console table pasted into ONE cell:
    db ack batch threads rec/s p50 p99 max stored mem disk errs

Run (needs matplotlib + openpyxl):
    python -I scripts/analyze_results.py [--xlsx results/benchmark_results.xlsx] [--out results/charts]

Prints the numbers behind the charts and writes five PNGs:
    01-throughput-heatmap  02-batching-effect  03-thread-scaling  04-throughput-vs-p99  05-memory
"""
import argparse
import csv
import math
import statistics
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import openpyxl
from matplotlib import font_manager
from matplotlib.colors import LinearSegmentedColormap, to_rgb
from matplotlib.patches import PathPatch, Rectangle
from matplotlib.path import Path as MPath
from matplotlib.ticker import FuncFormatter, NullFormatter
from matplotlib.transforms import IdentityTransform

# ------------------------------------------------------------------ palette (reference instance, light mode)
INK, INK2 = "#191919", "#666666"
GRID, AXIS, SURFACE, GRAY = "#e7e7e7", "#c2c2c2", "#ffffff", "#c2c2c2"
BLUE = {100: "#cce3fd", 150: "#b6d5f8", 200: "#9dc8f7", 250: "#84b9f3", 300: "#6aabf1", 350: "#519ced",
        400: "#338ced", 450: "#257de0", 500: "#2370cd", 550: "#1b64be", 600: "#1757ac", 650: "#0f4a96",
        700: "#0e3d7e"}

TARGET_RECORDS = 1_000_000
NAMES = {"postgres": "Postgres", "redis": "Redis", "mongo": "MongoDB", "cassandra": "Cassandra",
         "cockroach": "CockroachDB", "memcached": "Memcached", "clickhouse": "ClickHouse"}
CONFIGS = [(1, 1), (1, 8), (1, 32), (100, 1), (100, 8), (100, 32)]  # (batch, threads)
COLS = ["db", "ack", "batch", "threads", "rec_s", "p50", "p99", "max", "stored", "mem_mb", "disk_mb", "errs"]
CONTAINER_LIMIT_MB = 2048


# ------------------------------------------------------------------ data
def parse_workbook(path):
    runs = []
    for ws in openpyxl.load_workbook(path, data_only=True).worksheets:
        for row in ws.iter_rows(values_only=True):
            cell = row[0] if row else None
            tok = cell.split() if isinstance(cell, str) else []
            if len(tok) != len(COLS) or tok[0] == "db":
                continue
            r = dict(zip(COLS, tok))
            for k in ("batch", "threads", "rec_s", "stored", "errs"):
                r[k] = int(r[k])
            for k in ("p50", "p99", "max", "mem_mb"):
                r[k] = float(r[k])
            r["disk_mb"] = None if r["disk_mb"] == "n/a" else float(r["disk_mb"])
            r["partial"] = r["stored"] < TARGET_RECORDS
            runs.append(r)
    keys = [(r["db"], r["batch"], r["threads"]) for r in runs]
    assert len(keys) == len(set(keys)), "duplicate (db, batch, threads) rows"
    return {(r["db"], r["batch"], r["threads"]): r for r in runs}


def other_samples(results_dir):
    """Throughput of the same cells from every other full-size single-node run, to estimate run-to-run noise."""
    files = [results_dir / "summary-ingest.csv", results_dir / "archive" / "summary-v1-with-leftover-cassandra.csv",
             results_dir / "replication" / "summary-ingest.csv"]
    out = {}
    for f in files:
        if not f.exists():
            continue
        for row in csv.DictReader(open(f)):
            if row["db"].endswith("-repl") or row.get("replication_ack", "NONE") not in ("NONE", ""):
                continue
            if row.get("records_target") != str(TARGET_RECORDS) or row.get("secondary_indexes") != "1":
                continue
            out.setdefault((row["db"], int(row["batch_size"]), int(row["threads"])), []).append(int(row["records_per_s"]))
    return out


def compact(v):
    if v >= 1e6:
        return f"{v / 1e6:.0f}M" if v % 1e6 == 0 else f"{v / 1e6:.1f}M"
    if v >= 1e4 or (v >= 1e3 and v % 1e3 == 0):
        return f"{v / 1e3:.0f}K"
    if v >= 1e3:
        return f"{v / 1e3:.1f}K"
    return f"{v:.0f}"


def luminance(rgb):
    def ch(c):
        return c / 12.92 if c <= 0.03928 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = (ch(c) for c in rgb)
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def text_on(fill):
    """White or near-black ink, whichever has more contrast on the fill."""
    lf = luminance(to_rgb(fill))
    contrast = lambda l: (max(lf, l) + 0.05) / (min(lf, l) + 0.05)
    return "#ffffff" if contrast(1.0) >= contrast(luminance(to_rgb(INK))) else INK


# ------------------------------------------------------------------ drawing helpers
def setup_font():
    have = {f.name for f in font_manager.fontManager.ttflist}
    plt.rcParams["font.family"] = next((f for f in ("Helvetica Neue", "Helvetica", "Arial") if f in have), "DejaVu Sans")


def new_fig(w, h):
    return plt.figure(figsize=(w / 100, h / 100), dpi=100, facecolor=SURFACE)


def heading(fig, w, h, title, subtitle):
    fig.text(28 / w, 1 - 26 / h, title, fontsize=15, fontweight="bold", color=INK, ha="left", va="top")
    fig.text(28 / w, 1 - 54 / h, subtitle, fontsize=10.5, color=INK2, ha="left", va="top", linespacing=1.5)


def rounded_path(x0, y0, x1, y1, r, end):
    """Pixel-space bar, square at the baseline, 4px-rounded at the data end ('top' or 'right')."""
    r = min(r, (x1 - x0) / 2, (y1 - y0) / 2)
    M, L, C, Z = MPath.MOVETO, MPath.LINETO, MPath.CURVE3, MPath.CLOSEPOLY
    if end == "top":
        v = [(x0, y0), (x0, y1 - r), (x0, y1), (x0 + r, y1), (x1 - r, y1), (x1, y1), (x1, y1 - r), (x1, y0), (x0, y0)]
        c = [M, L, C, C, L, C, C, L, Z]
    else:
        v = [(x0, y0), (x0, y1), (x1 - r, y1), (x1, y1), (x1, y1 - r), (x1, y0 + r), (x1, y0), (x1 - r, y0), (x0, y0)]
        c = [M, L, L, C, C, L, C, C, Z]
    return MPath(v, c)


def rbar(ax, xa, ya, xb, yb, color, end, r=4):
    """Bar spanning data rect (xa,ya)-(xb,yb), drawn in pixel space so the rounding is exactly r px."""
    p, q = ax.transData.transform((xa, ya)), ax.transData.transform((xb, yb))
    path = rounded_path(min(p[0], q[0]), min(p[1], q[1]), max(p[0], q[0]), max(p[1], q[1]), r, end)
    ax.add_patch(PathPatch(path, facecolor=color, edgecolor="none", transform=IdentityTransform(), clip_on=False, zorder=3))


def quiet_axes(ax, keep=("bottom",)):
    for side, sp in ax.spines.items():
        sp.set_visible(side in keep)
        sp.set_color(AXIS)
        sp.set_linewidth(0.9)
    ax.set_facecolor(SURFACE)
    ax.tick_params(which="both", colors=INK2, length=0, labelsize=9.5)


def log_ticks(ax, axis="x"):
    fmt = FuncFormatter(lambda v, _: compact(v))
    a = ax.xaxis if axis == "x" else ax.yaxis
    a.set_major_formatter(fmt)
    a.set_minor_formatter(NullFormatter())


def save(fig, out, name):
    path = out / name
    fig.savefig(path, dpi=100, facecolor=SURFACE)
    plt.close(fig)
    print("wrote", path)


# ------------------------------------------------------------------ charts
def chart_heatmap(d, order, extra, out):
    W, H = 1180, 600
    fig = new_fig(W, H)
    heading(fig, W, H, "Ingestion throughput, records per second",
            "1M records, one node per database (2 GB, 2 CPUs), one run per cell. Colour is on a log scale: darker = faster.")
    ax = fig.add_axes([0.135, 0.20, 0.845, 0.56])
    n = len(order)
    ax.set_xlim(0, 6)
    ax.set_ylim(n, 0)
    ax.axis("off")
    cmap = LinearSegmentedColormap.from_list("blue", [BLUE[k] for k in sorted(BLUE)])
    lo, hi = 1.0, 6.0  # log10 of 10 .. 1,000,000
    for ri, db in enumerate(order):
        ax.text(-0.1, ri + 0.5, NAMES[db], ha="right", va="center", fontsize=11.5, color=INK, fontweight="bold")
        for ci, (b, t) in enumerate(CONFIGS):
            r = d[(db, b, t)]
            fill = cmap((math.log10(r["rec_s"]) - lo) / (hi - lo))
            ax.add_patch(Rectangle((ci, ri), 1, 1, facecolor=fill, edgecolor=SURFACE, linewidth=1.6))
            seen = [r["rec_s"]] + extra.get((db, b, t), [])
            noisy = len(seen) > 1 and max(seen) / min(seen) > 1.5
            label = compact(r["rec_s"]) + ("\u2020" if r["partial"] else "") + ("\u2021" if noisy else "")
            ax.text(ci + 0.5, ri + 0.5, label, ha="center", va="center", fontsize=11.5, color=text_on(fill), fontweight="bold")
    for g, (x, name) in enumerate([(1.5, "1 record per request"), (4.5, "100 records per request")]):
        ax.text(x, -0.62, name, ha="center", va="bottom", fontsize=11, color=INK, fontweight="bold")
        ax.plot([g * 3 + 0.08, g * 3 + 2.92], [-0.55, -0.55], color=AXIS, lw=1, clip_on=False)
    for ci, (b, t) in enumerate(CONFIGS):
        ax.text(ci + 0.5, -0.2, f"{t} thread{'s' if t > 1 else ''}", ha="center", va="bottom", fontsize=9.5, color=INK2)
    # colour scale
    cb = fig.add_axes([0.135, 0.095, 0.30, 0.022])
    cb.imshow([[i / 255 for i in range(256)]], aspect="auto", cmap=cmap, extent=(lo, hi, 0, 1))
    cb.set_yticks([])
    cb.set_xticks(range(1, 7))
    cb.set_xticklabels(["10", "100", "1K", "10K", "100K", "1M"])
    quiet_axes(cb, keep=())
    cb.tick_params(labelsize=9, pad=3)
    fig.text(0.445, 0.106, "records / second", fontsize=9, color=INK2, va="center")
    fig.text(0.98, 0.075, "\u2020 hit the 120 s time cap before all 1M records were written; the rate is still valid.",
             fontsize=9, color=INK2, ha="right")
    fig.text(0.98, 0.04, "\u2021 other runs of the same setting differ by more than 1.5x; treat this cell as unreliable.",
             fontsize=9, color=INK2, ha="right")
    save(fig, out, "01-throughput-heatmap.png")


def chart_batching(d, order, out):
    W, H = 1100, 540
    fig = new_fig(W, H)
    heading(fig, W, H, "Sending 100 records per request instead of 1 speeds up every database",
            "Throughput at 8 client threads. Dumbbell = same database, same load, only the request size changes.")
    ax = fig.add_axes([0.13, 0.15, 0.68, 0.62])
    n = len(order)
    ax.set_xscale("log")
    ax.set_xlim(20, 2.2e6)
    ax.set_ylim(n - 0.4, -0.6)
    quiet_axes(ax)
    ax.xaxis.grid(True, color=GRID, lw=1)
    ax.set_axisbelow(True)
    log_ticks(ax)
    ax.set_yticks(range(n))
    ax.set_yticklabels([NAMES[x] for x in order], fontsize=11.5, color=INK)
    ax.tick_params(axis="y", pad=8)
    ax.set_xlabel("records per second (log scale)", fontsize=9.5, color=INK2, labelpad=8)
    fig.text(0.865, 0.775, "speed-up", fontsize=9.5, color=INK2, ha="left", va="bottom")
    for i, db in enumerate(order):
        a, b = d[(db, 1, 8)]["rec_s"], d[(db, 100, 8)]["rec_s"]
        ax.plot([a, b], [i, i], color=BLUE[150], lw=3, solid_capstyle="round", zorder=2)
        ax.plot(a, i, "o", ms=10, mfc=BLUE[250], mec=SURFACE, mew=2, zorder=3)
        ax.plot(b, i, "o", ms=10, mfc=BLUE[600], mec=SURFACE, mew=2, zorder=3)
        ax.annotate(compact(a), (a, i), xytext=(-11, 0), textcoords="offset points", ha="right", va="center", fontsize=9.5, color=INK2)
        ax.annotate(compact(b), (b, i), xytext=(11, 0), textcoords="offset points", ha="left", va="center", fontsize=9.5, color=INK2)
    # speed-up column, aligned to the rows (axes -> figure coordinates)
    for i, db in enumerate(order):
        a, b = d[(db, 1, 8)]["rec_s"], d[(db, 100, 8)]["rec_s"]
        yfig = ax.transData.transform((1, i))[1] / H
        fig.text(0.865, yfig, f"\u00d7{b / a:.0f}" if b / a >= 10 else f"\u00d7{b / a:.1f}", fontsize=11.5, color=INK,
                 fontweight="bold", ha="left", va="center")
    # key
    for x, color, text in [(0.13, BLUE[250], "1 record per request"), (0.31, BLUE[600], "100 records per request")]:
        fig.add_artist(plt.Line2D([x + 0.007], [0.835], marker="o", ms=10, mfc=color, mec=SURFACE, mew=2, transform=fig.transFigure))
        fig.text(x + 0.02, 0.835, text, fontsize=10, color=INK, va="center")
    save(fig, out, "02-batching-effect.png")


def chart_threads(d, order, out):
    W, H = 1320, 800
    fig = new_fig(W, H)
    heading(fig, W, H, "Past 8 threads, batched writes stop scaling; Postgres, Cassandra and MongoDB get slower",
            "Throughput with 100 records per request, at 1, 8 and 32 client threads. Blue bar = best of the three.\n"
            "Each panel has its own scale, so compare the shape of the bars, not their heights.")
    ncol, pw, ph = 4, 270, 205
    gx, left = 42, 36
    tops = [1 - 185 / H, 1 - 515 / H]
    for i in range(8):
        r, c = divmod(i, ncol)
        rect = [(left + c * (pw + gx)) / W, tops[r] - ph / H, pw / W, ph / H]
        if i >= len(order):
            continue
        db = order[i]
        vals = [d[(db, 100, t)]["rec_s"] for t in (1, 8, 32)]
        best = max(range(3), key=lambda k: vals[k])
        ax = fig.add_axes(rect)
        ax.set_xlim(-0.6, 2.6)
        ax.set_ylim(0, max(vals) * 1.22)
        ax.set_autoscale_on(False)
        quiet_axes(ax)
        ax.set_yticks([])
        ax.set_xticks([0, 1, 2])
        ax.set_xticklabels(["1", "8", "32"])
        ax.set_xlabel("client threads", fontsize=9, color=INK2, labelpad=6)
        ax.text(0, 1.2, NAMES[db], transform=ax.transAxes, fontsize=12, fontweight="bold", color=INK, va="bottom")
        note = ("still scaling at 32 threads" if best == 2
                else f"32 threads: {(vals[2] / vals[best] - 1) * 100:+.0f}% vs best".replace("-", "\u2212"))
        ax.text(0, 1.07, note, transform=ax.transAxes, fontsize=9.5, color=INK2, va="bottom")
        fig.canvas.draw()
        for k, v in enumerate(vals):
            rbar(ax, k - 0.12, 0, k + 0.12, v, BLUE[450] if k == best else GRAY, "top")
            ax.text(k, v + max(vals) * 0.03, compact(v), ha="center", va="bottom", fontsize=10, color=INK,
                    fontweight="bold" if k == best else "normal")
    save(fig, out, "03-thread-scaling.png")


def chart_tail(d, order, out):
    W, H = 1100, 660
    fig = new_fig(W, H)
    heading(fig, W, H, "From 8 to 32 threads, p99 latency rises for every database except ClickHouse",
            "100 records per request. Each arrow starts at 8 threads (dot) and ends at 32 threads (arrowhead).\n"
            "p99 is the time of one 100-record request. Better = further right (faster) and lower (steadier).")
    ax = fig.add_axes([0.09, 0.13, 0.88, 0.62])
    ax.set_xscale("log")
    ax.set_yscale("log")
    ax.set_xlim(2e3, 1.6e6)
    ax.set_ylim(1, 3000)
    quiet_axes(ax, keep=("bottom", "left"))
    ax.grid(True, which="major", color=GRID, lw=1)
    ax.set_axisbelow(True)
    log_ticks(ax, "x")
    log_ticks(ax, "y")
    ax.set_xlabel("records per second (log scale)", fontsize=9.5, color=INK2, labelpad=8)
    ax.set_ylabel("p99 latency, ms (log scale)", fontsize=9.5, color=INK2, labelpad=8)
    side = {"memcached": "left", "redis": "left", "postgres": "right", "mongo": "left", "cockroach": "left",
            "cassandra": "left", "clickhouse": "left"}
    for db in order:
        a, b = d[(db, 100, 8)], d[(db, 100, 32)]
        ax.annotate("", xy=(b["rec_s"], b["p99"]), xytext=(a["rec_s"], a["p99"]),
                    arrowprops=dict(arrowstyle="-|>", color=BLUE[600], lw=2, shrinkA=0, shrinkB=0, mutation_scale=15))
        ax.plot(a["rec_s"], a["p99"], "o", ms=10, mfc=BLUE[600], mec=SURFACE, mew=2, zorder=4)
        dx = -12 if side[db] == "left" else 12
        ax.annotate(NAMES[db], (a["rec_s"], a["p99"]), xytext=(dx, 0), textcoords="offset points",
                    ha="right" if dx < 0 else "left", va="center", fontsize=11, color=INK, fontweight="bold")
    save(fig, out, "04-throughput-vs-p99.png")


def chart_memory(d, out):
    peaks = {db: max(d[(db, b, t)]["mem_mb"] for b, t in CONFIGS) for db in NAMES}
    order = sorted(peaks, key=peaks.get, reverse=True)
    W, H = 1000, 480
    fig = new_fig(W, H)
    heading(fig, W, H, "Cassandra and CockroachDB use nearly all of their 2 GB container",
            "Peak container memory (docker stats, includes file cache) over the six ingestion runs of each database.\n"
            "Redis and Memcached keep the whole dataset in RAM; the others spill to disk.")
    ax = fig.add_axes([0.13, 0.12, 0.80, 0.60])
    n = len(order)
    ax.set_xlim(0, 2400)
    ax.set_ylim(n - 0.45, -0.55)
    ax.set_autoscale_on(False)
    quiet_axes(ax, keep=("left",))
    ax.xaxis.grid(True, color=GRID, lw=1)
    ax.set_axisbelow(True)
    ax.set_xticks([0, 500, 1000, 1500, 2000])
    ax.set_xticklabels(["0", "500", "1,000", "1,500", "2,000"])
    ax.set_yticks(range(n))
    ax.set_yticklabels([NAMES[x] for x in order], fontsize=11.5, color=INK)
    ax.tick_params(axis="y", pad=8)
    ax.set_xlabel("MB", fontsize=9.5, color=INK2, labelpad=6)
    fig.canvas.draw()
    ax.plot([CONTAINER_LIMIT_MB] * 2, [-0.55, n - 0.45], color=INK2, lw=1.1, dashes=(5, 3.5), zorder=2)
    ax.text(CONTAINER_LIMIT_MB, -0.62, "container limit 2,048 MB", ha="center", va="bottom", fontsize=9.5, color=INK2)
    for i, db in enumerate(order):
        near = peaks[db] >= 0.9 * CONTAINER_LIMIT_MB
        rbar(ax, 0, i - 0.22, peaks[db], i + 0.22, BLUE[450] if near else BLUE[250], "right")
        if near:  # the dashed limit line runs right past the bar end, so print the value inside the bar
            ax.text(peaks[db] - 24, i, f"{peaks[db]:,.0f} MB", ha="right", va="center", fontsize=10, color="#ffffff",
                    fontweight="bold", zorder=5)
        else:
            ax.text(peaks[db] + 24, i, f"{peaks[db]:,.0f} MB", ha="left", va="center", fontsize=10, color=INK, zorder=5)
    save(fig, out, "05-memory.png")


# ------------------------------------------------------------------ printed analysis
def print_analysis(d, order, extra):
    print("\n== throughput, records/s  (\u2020 = ran out of time before 1M)")
    print(f"{'':12}" + "".join(f"b{b}/t{t:<3}".rjust(11) for b, t in CONFIGS))
    for db in order:
        print(f"{NAMES[db]:12}" + "".join((compact(d[(db, b, t)]['rec_s']) + ('\u2020' if d[(db, b, t)]['partial'] else '')).rjust(11) for b, t in CONFIGS))
    print("\n== p99 latency of one request, ms")
    for db in order:
        print(f"{NAMES[db]:12}" + "".join(f"{d[(db, b, t)]['p99']:.1f}".rjust(11) for b, t in CONFIGS))
    print("\n== batching speed-up at 8 threads (100 vs 1 record per request)")
    for db in order:
        print(f"{NAMES[db]:12} x{d[(db, 100, 8)]['rec_s'] / d[(db, 1, 8)]['rec_s']:.1f}")
    print("\n== threads: change from 8 to 32 threads")
    for b in (1, 100):
        for db in order:
            a, c = d[(db, b, 8)], d[(db, b, 32)]
            print(f"batch {b:<3} {NAMES[db]:12} throughput {c['rec_s'] / a['rec_s'] - 1:+.0%}   p99 x{c['p99'] / a['p99']:.1f}")
    print("\n== peak container memory, MB")
    for db in order:
        print(f"{NAMES[db]:12} {max(d[(db, b, t)]['mem_mb'] for b, t in CONFIGS):.0f}")
    print("\n== run-to-run noise: same cell, other full-size runs of the same configuration")
    ratios = []
    for key, r in d.items():
        samples = [r["rec_s"]] + extra.get(key, [])
        if len(samples) > 1:
            ratios.append((max(samples) / min(samples), key, sorted(samples)))
    ratios.sort(reverse=True)
    print(f"cells with >=2 samples: {len(ratios)}; median max/min = x{statistics.median(x[0] for x in ratios):.2f}; "
          f"cells differing by >1.5x: {sum(x[0] > 1.5 for x in ratios)}")
    for ratio, (db, b, t), s in ratios[:6]:
        print(f"  x{ratio:.1f}  {NAMES[db]} batch {b} threads {t}: {s}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--xlsx", default="results/benchmark_results.xlsx")
    ap.add_argument("--out", default="results/charts")
    args = ap.parse_args()
    xlsx, out = Path(args.xlsx), Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    setup_font()

    d = parse_workbook(xlsx)
    missing = [(db, b, t) for db in NAMES for b, t in CONFIGS if (db, b, t) not in d]
    assert not missing, f"workbook is missing cells: {missing}"
    order = sorted(NAMES, key=lambda db: d[(db, 100, 8)]["rec_s"], reverse=True)

    extra = other_samples(xlsx.parent)
    print_analysis(d, order, extra)
    chart_heatmap(d, order, extra, out)
    chart_batching(d, order, out)
    chart_threads(d, order, out)
    chart_tail(d, order, out)
    chart_memory(d, out)


if __name__ == "__main__":
    main()
