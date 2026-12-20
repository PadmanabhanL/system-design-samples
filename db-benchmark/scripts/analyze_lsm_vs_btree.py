#!/usr/bin/env python3
"""
Analyse results/lsm-vs-btree/summary-ingest-scale.csv and draw three charts into results/charts/:
  06-key-order-penalty   random-key throughput as % of sequential-key throughput, small vs large data
  07-write-amplification disk bytes written / bytes ingested, sequential vs random keys, large data
  08-throughput-over-time per-second throughput during the large runs (5 s rolling mean)

Run:  python -I scripts/analyze_lsm_vs_btree.py [--dirs results/lsm-vs-btree results/lsm-vs-btree-rep2 ...] [--out results/charts]
      Repetitions in several directories are combined: each cell shows its median run, and print_table shows the spread.
Needs matplotlib. Prints the numbers behind the charts.
"""
import argparse
import csv
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.ticker import FuncFormatter

INK, INK2, GRID, AXIS = "#191919", "#666666", "#e7e7e7", "#c2c2c2"
SEQ, RND = "#8f8f8f", "#1757ac"  # gray = baseline (sequential keys), blue = the condition under test (random keys)
SMALL_N, LARGE_N = "1000000", "20000000"
NAMES = {"postgres": "Postgres", "mongo": "MongoDB", "cockroach": "CockroachDB", "clickhouse": "ClickHouse",
         "cassandra": "Cassandra", "redis": "Redis", "memcached": "Memcached", "dynamodb": "DynamoDB Local"}
ENGINE = {"postgres": "B-tree", "mongo": "B-tree", "cockroach": "LSM", "clickhouse": "merge-tree", "cassandra": "LSM",
          "redis": "hash, in-RAM", "memcached": "hash, in-RAM", "dynamodb": "hash"}


def load(dirs):
    """(db, size, order) -> the MEDIAN run (by records/s) across all directories given, so every figure is a real run.

    Within one directory a later row replaces an earlier one for the same cell (a rerun after a failed attempt).
    The chosen row gets _n (runs), _min and _max records/s so the spread can be shown, and _dir for its time series.
    """
    runs = {}
    for d in dirs:
        per_dir = {}
        for r in csv.DictReader(open(Path(d) / "summary-ingest-scale.csv")):
            if r["nodes"] != "1":
                continue  # clusters are handled by load_cluster()
            size = "small" if r["records_target"] in (SMALL_N, "200000") else "large"
            if r["db"] == "cassandra" and r["records_target"] == "8000000":
                size = "large"
            r["_dir"] = str(d)
            per_dir[(r["db"], size, r["key_order"])] = r
        for k, r in per_dir.items():
            runs.setdefault(k, []).append(r)
    cell = {}
    for k, rs in runs.items():
        rs = sorted(rs, key=lambda r: float(r["records_per_s"]))
        r = rs[(len(rs) - 1) // 2]  # lower median
        r["_n"] = len(rs)
        r["_min"], r["_max"] = float(rs[0]["records_per_s"]), float(rs[-1]["records_per_s"])
        cell[k] = r
    return cell


def load_cluster(d):
    """(db, size, order, ack) -> row for the 3-node clusters; a later row replaces an earlier (failed/partial) one."""
    cell = {}
    for r in csv.DictReader(open(Path(d) / "summary-ingest-scale.csv")):
        if r["nodes"] == "1":
            continue
        size = "small" if r["records_target"] == SMALL_N else "large"
        cell[(r["db"].removesuffix("-repl"), size, r["key_order"], r["replication_ack"].lower())] = r
    return cell


def style(ax):
    for s in ("top", "right", "left"):
        ax.spines[s].set_visible(False)
    ax.spines["bottom"].set_color(AXIS)
    ax.tick_params(colors=INK2, length=0, labelsize=10)
    ax.set_axisbelow(True)


def title(fig, head, sub, y=0.985):
    fig.text(0.02, y, head, fontsize=15, fontweight="bold", color=INK, va="top")
    fig.text(0.02, y - 0.055, sub, fontsize=10.5, color=INK2, va="top", linespacing=1.4)


def ratio(cell, db, size):
    a, b = cell.get((db, size, "sequential")), cell.get((db, size, "random"))
    if not a or not b or a["errors"] != "0" and db not in ("redis", "clickhouse"):
        return None
    return float(b["records_per_s"]) / float(a["records_per_s"]) * 100


def chart_penalty(cell, out):
    dbs = sorted((d for d in NAMES if ratio(cell, d, "small") or ratio(cell, d, "large")),
                 key=lambda d: (ratio(cell, d, "large") or ratio(cell, d, "small")))
    fig, ax = plt.subplots(figsize=(10, 6.2))
    fig.subplots_adjust(left=0.2, right=0.96, top=0.78, bottom=0.2)
    loss = lambda d: round(100 - ratio(cell, d, "large"))
    title(fig, f"Random keys cut large-data write speed {loss('mongo')}% on MongoDB, {loss('postgres')}% on Postgres",
          "Throughput with random keys as % of sequential keys, same data size, 8 threads, batch 100, 100 B records.\n"
          "100% = key order makes no difference. Large = 20M records (several times the 2 GB container); small = 1M.\n"
          f"CockroachDB is an LSM and still loses {loss('cockroach')}%, so \"LSM\" alone does not protect against random keys.")
    ax.axvline(100, color=AXIS, lw=1)
    for i, db in enumerate(dbs):
        s, l = ratio(cell, db, "small"), ratio(cell, db, "large")
        if s and l:
            ax.plot([s, l], [i, i], color=AXIS, lw=2, zorder=1)
        if s:
            ax.scatter(s, i, s=90, facecolor="white", edgecolor=RND, lw=2, zorder=3)
            ax.text(s + (4 if not l or s >= l else -4), i + 0.27, f"{s:.0f}%", ha="left" if not l or s >= l else "right",
                    fontsize=9, color=INK2)
        if l:
            ax.scatter(l, i, s=90, color=RND, zorder=3)
            right = not s or l > s or l < 15  # keep labels of points near the axis edge on the inside
            ax.text(l + (4 if right else -4), i + 0.27, f"{l:.0f}%", ha="left" if right else "right",
                    fontsize=9.5, color=INK, fontweight="bold")
    ax.set_yticks(range(len(dbs)))
    ax.set_yticklabels([f"{NAMES[d]}{'†' if d in ('redis', 'memcached') else ''}\n{ENGINE[d]}" for d in dbs], fontsize=10,
                       color=INK, linespacing=1.3)
    ax.set_ylim(-0.6, len(dbs) - 0.4)
    ax.set_xlim(0, 125)
    ax.xaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:.0f}%"))
    ax.grid(axis="x", color=GRID, lw=0.8)
    style(ax)
    ax.scatter([], [], s=70, facecolor="white", edgecolor=RND, lw=2, label="small data (fits in RAM)")
    ax.scatter([], [], s=70, color=RND, label="large data (20M records)")
    ax.legend(loc="lower right", frameon=False, fontsize=10, labelcolor=INK2)
    note = ("Cassandra and DynamoDB have no large point: Cassandra was OOM-killed at 2 GB on sequential keys; DynamoDB Local cannot hold 20M.\n"
            "† Memory stores: at the large size Redis stopped at its memory limit and Memcached evicted 66%, so these points do not measure disk behaviour.\n"
            "MongoDB and CockroachDB random runs hit the 600 s cap.\n" + runs_note(cell, dbs))
    fig.text(0.02, 0.012, note, fontsize=8.5, color=INK2, va="bottom", linespacing=1.4)
    fig.savefig(out / "06-key-order-penalty.png", dpi=170, facecolor="white")
    plt.close(fig)


def chart_amp(cell, out):
    dbs = [d for d in ("postgres", "mongo", "cockroach", "clickhouse")
           if (d, "large", "sequential") in cell and (d, "large", "random") in cell]
    fig, ax = plt.subplots(figsize=(10, 4.9))
    fig.subplots_adjust(left=0.17, right=0.93, top=0.76, bottom=0.12)
    title(fig, "Random keys multiply disk writes 2–12× on three of four engines",
          "Bytes written to disk per byte ingested (Docker block I/O, large data, 20M records). Lower is better.\n"
          "ClickHouse barely changes; MongoDB writes 37 bytes to disk for every byte it ingests.")
    h = 0.34
    for i, db in enumerate(dbs):
        for j, (order, color) in enumerate((("sequential", SEQ), ("random", RND))):
            v = float(cell[(db, "large", order)]["write_amp_settled"])
            y = i + (j - 0.5) * (h + 0.04)
            ax.barh(y, v, height=h, color=color)
            ax.text(v + 0.5, y, f"{v:.1f}×", va="center", fontsize=10, color=INK, fontweight="bold" if order == "random" else "normal")
    ax.set_yticks(range(len(dbs)))
    ax.set_yticklabels([f"{NAMES[d]}\n{ENGINE[d]}" for d in dbs], fontsize=10, color=INK, linespacing=1.3)
    ax.invert_yaxis()
    ax.set_xlim(0, 42)
    ax.grid(axis="x", color=GRID, lw=0.8)
    style(ax)
    ax.xaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:.0f}×"))
    from matplotlib.patches import Patch
    ax.legend(handles=[Patch(color=SEQ, label="sequential keys"), Patch(color=RND, label="random keys")],
              loc="lower right", frameon=False, fontsize=10, labelcolor=INK2)
    fig.text(0.02, 0.012, "Ingested bytes approximated as payload + 64 B per record. Counter re-read 10 s after the run to include flush/checkpoint/compaction.\n"
             "Partial runs (MongoDB and CockroachDB random hit the 600 s cap) are normalised by records actually written.",
             fontsize=8.5, color=INK2, va="bottom", linespacing=1.4)
    fig.savefig(out / "07-write-amplification.png", dpi=170, facecolor="white")
    plt.close(fig)


def series(d, run_id):
    rows = list(csv.DictReader(open(Path(d) / "timeseries" / f"{run_id}.csv")))[:-1]  # drop partial last second
    xs = [int(r["second"]) for r in rows]
    ys = [int(r["units"]) / 1000 for r in rows]
    sm = [sum(ys[max(0, i - 4):i + 1]) / len(ys[max(0, i - 4):i + 1]) for i in range(len(ys))]
    return xs, sm


def chart_time(cell, d, out):
    dbs = [x for x in ("postgres", "mongo", "cockroach", "clickhouse") if (x, "large", "random") in cell]
    fig, axes = plt.subplots(2, 2, figsize=(11, 7.4), sharey=False)
    fig.subplots_adjust(left=0.08, right=0.97, top=0.8, bottom=0.08, hspace=0.38, wspace=0.22)
    title(fig, "With random keys, write throughput decays as the data grows",
          "Records written per second (thousands, 5 s rolling mean) while loading 20M records, 8 threads, batch 100.\n"
          "MongoDB and CockroachDB random runs were stopped by the 600 s cap; sequential runs finished (x-axes differ).")
    for ax, db in zip(axes.flat, dbs):
        for order, color, label in (("sequential", SEQ, "sequential keys"), ("random", RND, "random keys")):
            r = cell[(db, "large", order)]
            xs, ys = series(r["_dir"], r["run_id"])
            ax.plot(xs, ys, color=color, lw=2, solid_capstyle="round")
            ax.text(xs[-1], ys[-1], f"  {label}", color=color if order == "random" else INK2, fontsize=9, va="center",
                    fontweight="bold" if order == "random" else "normal", clip_on=False)
        ax.set_title(f"{NAMES[db]} ({ENGINE[db]})", loc="left", fontsize=11.5, color=INK, fontweight="bold")
        ax.set_ylim(bottom=0)
        ax.set_xlim(left=0)
        ax.grid(axis="y", color=GRID, lw=0.8)
        ax.set_xlabel("seconds", fontsize=9, color=INK2)
        style(ax)
        ax.margins(x=0.0)
        ax.set_xlim(0, ax.get_xlim()[1] * 1.0)
        ax.figure.canvas.draw()
    for ax in axes.flat[len(dbs):]:
        ax.axis("off")
    for ax in axes.flat:
        ax.set_xlim(right=ax.get_xlim()[1] * 1.28)
    fig.text(0.02, 0.012, "One run per line (the median run of each cell). Per-second throughput is noisy; the smoothing hides short stalls (see results/lsm-vs-btree*/timeseries/).",
             fontsize=8.5, color=INK2, va="bottom")
    fig.savefig(out / "08-throughput-over-time.png", dpi=170, facecolor="white")
    plt.close(fig)


def chart_reads(out, path="results/reads/summary-point-read.csv", threads="8"):
    """Point reads at 8 threads: 1M records (cached) vs 20M records (several times RAM)."""
    if not Path(path).exists():
        return
    cell = {}
    for r in csv.DictReader(open(path)):
        if r["threads"] == threads:
            size = "small" if int(r["records_loaded"]) <= 1_000_000 else "large"
            cell[(r["db"], size)] = r
    dbs = [d for d in ("redis", "memcached", "postgres", "mongo", "cockroach", "dynamodb", "clickhouse") if (d, "small") in cell]
    fig, ax = plt.subplots(figsize=(10, 5.6))
    fig.subplots_adjust(left=0.2, right=0.95, top=0.78, bottom=0.2)
    title(fig, "Larger-than-RAM data cuts point reads 40-50% on three engines",
          f"Verified single-key reads per second (thousands), uniform random keys, {threads} threads.\n"
          "While cached, the Docker network round trip dominates, so most engines look alike. ClickHouse is not a point-read engine.")
    h = 0.34
    for i, db in enumerate(dbs):
        for j, (size, color) in enumerate((("small", SEQ), ("large", RND))):
            r = cell.get((db, size))
            if not r:
                continue
            v = float(r["reads_per_s"]) / 1000
            y = i + (j - 0.5) * (h + 0.04)
            ax.barh(y, v, height=h, color=color)
            ax.text(v + 0.5, y, f"{v:.1f}K  (p99 {float(r['p99_ms']):.1f} ms)", va="center", fontsize=9, color=INK,
                    fontweight="bold" if size == "large" else "normal")
    ax.set_yticks(range(len(dbs)))
    ax.set_yticklabels([f"{NAMES[d]}\n{ENGINE[d]}" for d in dbs], fontsize=10, color=INK, linespacing=1.3)
    ax.invert_yaxis()
    ax.set_xlim(0, 52)
    ax.grid(axis="x", color=GRID, lw=0.8)
    style(ax)
    from matplotlib.patches import Patch
    ax.legend(handles=[Patch(color=SEQ, label="1M records (cached)"), Patch(color=RND, label="20M records (several times RAM)")],
              loc="lower right", frameon=False, fontsize=10, labelcolor=INK2)
    fig.text(0.02, 0.012, "Redis, Memcached and DynamoDB Local were not run at the large size (memory-bound / cannot hold it); DynamoDB small uses 200k records.\n"
             "Cassandra has no read result: a single 2 GB node could not be loaded reliably. Single run per bar.",
             fontsize=8.5, color=INK2, va="bottom", linespacing=1.4)
    fig.savefig(out / "10-point-reads.png", dpi=170, facecolor="white")
    plt.close(fig)


ACKS = ("leader", "quorum", "all")
ACK_SHADE = {"leader": "#9dc8f7", "quorum": "#338ced", "all": "#0e3d7e"}  # one hue, light to dark = stricter ack


def chart_replication(cl, out):
    dbs = [d for d in ("redis", "postgres", "mongo", "cockroach", "cassandra") if any(k[0] == d for k in cl)]
    fig, axes = plt.subplots(1, 2, figsize=(12, 6.6), sharey=True)
    fig.subplots_adjust(left=0.12, right=0.97, top=0.76, bottom=0.2, wspace=0.08)
    title(fig, "Strict acks cost up to ~45% of throughput; random keys cost ~80% on Postgres and MongoDB",
          "Records per second (thousands) on 3-node clusters, large data (20M records or the 300 s cap), 8 threads, batch 100.\n"
          "Bars darker = stricter ack: leader only, a quorum of replicas, or all replicas. CockroachDB only offers quorum (Raft).")
    h = 0.24
    for ax, order in zip(axes, ("sequential", "random")):
        for i, db in enumerate(dbs):
            for j, ack in enumerate(ACKS):
                r = cl.get((db, "large", order, ack))
                if not r:
                    continue
                v = float(r["records_per_s"]) / 1000
                y = i + (j - 1) * (h + 0.03)
                ax.barh(y, v, height=h, color=ACK_SHADE[ack])
                ax.text(v + 6, y, f"{v:.0f}K", va="center", fontsize=8.5, color=INK2)
        ax.set_title(f"{order} keys", loc="left", fontsize=12, color=INK, fontweight="bold")
        ax.set_xlim(0, 620)
        ax.grid(axis="x", color=GRID, lw=0.8)
        style(ax)
    axes[0].set_yticks(range(len(dbs)))
    axes[0].set_yticklabels([f"{NAMES[d]}{'†' if d == 'redis' else ''}\n{ENGINE[d]}" for d in dbs], fontsize=10, color=INK, linespacing=1.3)
    axes[0].invert_yaxis()
    from matplotlib.patches import Patch
    axes[1].legend(handles=[Patch(color=ACK_SHADE[a], label=f"ack = {a}") for a in ACKS], loc="lower right", frameon=False,
                   fontsize=10, labelcolor=INK2)
    fig.text(0.02, 0.012, "† Redis stopped at its memory limit after about 3.5M records (1,000+ rejected writes), so its rate is for that partial load.\n"
             "The random-key runs on Postgres, MongoDB and CockroachDB, and every Cassandra run, hit the 300 s cap before 20M records (partial-run averages). "
             "Single run per bar.", fontsize=8.5, color=INK2, va="bottom", linespacing=1.4)
    fig.savefig(out / "09-replication-ack-cost.png", dpi=170, facecolor="white")
    plt.close(fig)


def print_cluster_table(cl):
    print()
    print(f"{'cluster':11}{'size':6}{'order':11}{'leader':>9}{'quorum':>9}{'all':>9}   (rec/s)")
    for db in ("postgres", "mongo", "cassandra", "cockroach", "redis"):
        for size in ("small", "large"):
            for order in ("sequential", "random"):
                vals = [cl.get((db, size, order, a)) for a in ACKS]
                if not any(vals):
                    continue
                print(f"{db:11}{size:6}{order:11}" + "".join(f"{(v['records_per_s'] if v else '-'):>9}" for v in vals))


def spread(r):
    """max/min records/s across the runs of one cell (1.0 = identical); '-' with a single run."""
    return f"{r['_max'] / r['_min']:.2f}x" if r and r["_n"] > 1 else "-"


def runs_note(cell, dbs):
    """e.g. 'median of 3 runs for Postgres, MongoDB; one run for the rest'."""
    by_n = {}
    for d in dbs:
        ns = [cell[(d, sz, o)]["_n"] for sz in ("small", "large") for o in ("sequential", "random") if (d, sz, o) in cell]
        if ns:
            by_n.setdefault(min(ns), []).append(NAMES[d])
    parts = [f"Median of {n} runs: {', '.join(names)}." if n > 1 else f"One run: {', '.join(names)}."
             for n, names in sorted(by_n.items(), reverse=True)]
    return " ".join(parts)


def print_table(cell):
    print(f"{'db':11}{'size':6}{'n':>3}{'seq rec/s':>11}{'spread':>8}{'rnd rec/s':>11}{'spread':>8}{'rnd/seq':>9}{'amp seq':>9}{'amp rnd':>9}")
    for db in NAMES:
        for size in ("small", "large"):
            a, b = cell.get((db, size, "sequential")), cell.get((db, size, "random"))
            if not a and not b:
                continue
            g = lambda r, k: r[k] if r else "-"
            n = min(r["_n"] for r in (a, b) if r)
            rt = ratio(cell, db, size)
            print(f"{db:11}{size:6}{n:>3}{g(a,'records_per_s'):>11}{spread(a):>8}{g(b,'records_per_s'):>11}{spread(b):>8}"
                  f"{(f'{rt:.0f}%' if rt else '-'):>9}{g(a,'write_amp_settled'):>9}{g(b,'write_amp_settled'):>9}")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("--dirs", nargs="+", default=None,
                    help="result directories; repeats are taken as runs of the same cell (default: results/lsm-vs-btree*)")
    ap.add_argument("--out", default="results/charts")
    a = ap.parse_args()
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    dirs = a.dirs or sorted(str(x) for x in Path("results").glob("lsm-vs-btree*") if (x / "summary-ingest-scale.csv").exists())
    print("directories:", *dirs)
    cell = load(dirs)
    print_table(cell)
    chart_penalty(cell, out)
    chart_amp(cell, out)
    chart_time(cell, dirs[0], out)
    cl = load_cluster(dirs[0])
    print_cluster_table(cl)
    chart_replication(cl, out)
    chart_reads(out)
    print("wrote", *sorted(p.name for p in out.glob("[01][0-9]-*.png")))
