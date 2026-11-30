#!/usr/bin/env python3
"""Render benchmark CSVs to small standalone SVG charts.

No third-party dependencies — SVG is written directly, so this runs anywhere Python does.
Charts are committed as text; raw CSVs stay outside the repository.

  python charts.py --in <scratch-dir> --out docs/validation/overnight-benchmark/charts
"""
from __future__ import annotations
import argparse, csv, io, os

W, H = 720, 300
L, R, T, B = 70, 20, 30, 45          # margins
PLOT_W, PLOT_H = W - L - R, H - T - B
# Readable on both light and dark backgrounds; no reliance on colour alone.
INK, GRID, ACCENT, ACCENT2 = "#1f2933", "#d6dde3", "#2563eb", "#b45309"


def _scale(vals, lo=None, hi=None):
    lo = min(vals) if lo is None else lo
    hi = max(vals) if hi is None else hi
    if hi == lo:
        hi = lo + 1
    return lo, hi


def chart(path, title, series, xlabel, ylabel, xs_log=False, ylo=0):
    """series: list of (name, xs, ys, colour)."""
    all_x = [x for _, xs, _, _ in series for x in xs]
    all_y = [y for _, _, ys, _ in series for y in ys]
    if not all_x:
        return
    xlo, xhi = _scale(all_x)
    ylo_, yhi = _scale(all_y, lo=ylo)

    import math
    def px(x):
        if xs_log:
            a, b = math.log10(max(xlo, 1)), math.log10(max(xhi, 10))
            t = (math.log10(max(x, 1)) - a) / (b - a or 1)
        else:
            t = (x - xlo) / (xhi - xlo or 1)
        return L + t * PLOT_W
    def py(y):
        t = (y - ylo_) / (yhi - ylo_ or 1)
        return T + PLOT_H - t * PLOT_H

    o = [f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" '
         f'font-family="system-ui,-apple-system,Segoe UI,sans-serif" font-size="11">',
         f'<rect width="{W}" height="{H}" fill="none"/>',
         f'<text x="{L}" y="18" font-size="13" font-weight="600" fill="{INK}">{title}</text>']
    # gridlines + y ticks
    for i in range(5):
        y = T + PLOT_H * i / 4
        v = yhi - (yhi - ylo_) * i / 4
        o.append(f'<line x1="{L}" y1="{y:.1f}" x2="{L+PLOT_W}" y2="{y:.1f}" stroke="{GRID}" stroke-width="1"/>')
        o.append(f'<text x="{L-8}" y="{y+4:.1f}" text-anchor="end" fill="{INK}" opacity="0.75">{v:,.0f}</text>')
    # x ticks
    for i in range(5):
        t = i / 4
        xv = xlo + (xhi - xlo) * t
        if xs_log:
            xv = 10 ** (math.log10(max(xlo, 1)) + (math.log10(max(xhi, 10)) - math.log10(max(xlo, 1))) * t)
        x = px(xv)
        o.append(f'<text x="{x:.1f}" y="{T+PLOT_H+16}" text-anchor="middle" fill="{INK}" opacity="0.75">{xv:,.0f}</text>')
    o.append(f'<text x="{L+PLOT_W/2}" y="{H-8}" text-anchor="middle" fill="{INK}" opacity="0.8">{xlabel}</text>')
    o.append(f'<text x="14" y="{T+PLOT_H/2}" text-anchor="middle" fill="{INK}" opacity="0.8" '
             f'transform="rotate(-90 14 {T+PLOT_H/2})">{ylabel}</text>')

    for idx, (name, xs, ys, colour) in enumerate(series):
        pts = " ".join(f"{px(x):.1f},{py(y):.1f}" for x, y in zip(xs, ys))
        o.append(f'<polyline points="{pts}" fill="none" stroke="{colour}" stroke-width="2"/>')
        for x, y in zip(xs, ys):
            o.append(f'<circle cx="{px(x):.1f}" cy="{py(y):.1f}" r="2.5" fill="{colour}"/>')
        if len(series) > 1:
            o.append(f'<rect x="{L+PLOT_W-150}" y="{T+6+idx*16}" width="10" height="10" fill="{colour}"/>')
            o.append(f'<text x="{L+PLOT_W-134}" y="{T+15+idx*16}" fill="{INK}">{name}</text>')
    o.append("</svg>")
    with io.open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(o) + "\n")
    print(f"  wrote {os.path.basename(path)}")


def rows(p):
    return list(csv.DictReader(io.open(p, encoding="utf-8"))) if os.path.exists(p) else []


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--in", dest="src", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    S, O = a.src, a.out

    g = [r for r in rows(os.path.join(S, "geometry-bench.csv")) if r.get("triangles")]
    if g:
        tris = [int(r["triangles"]) for r in g]
        chart(os.path.join(O, "geometry-build-time.svg"),
              "BVH construction time vs triangle count",
              [("build ms", tris, [float(r["build_ms"]) for r in g], ACCENT)],
              "triangles", "milliseconds", xs_log=True)
        chart(os.path.join(O, "geometry-retained-memory.svg"),
              "Retained index memory vs triangle count",
              [("index MB", tris, [int(r["index_retained_kb"]) / 1024 for r in g], ACCENT)],
              "triangles", "MB", xs_log=True)
        chart(os.path.join(O, "picking-latency.svg"),
              "Ray-pick latency vs triangle count (flat with size)",
              [("median us", tris, [float(r["q_median_us"]) for r in g], ACCENT),
               ("p99 us", tris, [float(r["q_p99_us"]) for r in g], ACCENT2)],
              "triangles", "microseconds", xs_log=True)

    d = rows(os.path.join(S, "db-bench.csv"))
    if d:
        recs = [int(r["records"]) for r in d]
        chart(os.path.join(O, "database-latency.svg"),
              "Query latency vs record count (list/bbox/nearest are O(n))",
              [("getAll ms", recs, [float(r["get_all_ms"]) for r in d], ACCENT),
               ("nearest ms", recs, [float(r["nearest_ms"]) for r in d], ACCENT2)],
              "records", "milliseconds", xs_log=True)

    n = rows(os.path.join(S, "gnss-bench.csv"))
    bulk = [r for r in n if r.get("case") == "bulk"]
    if bulk:
        chart(os.path.join(O, "gnss-throughput.svg"),
              "NMEA throughput vs stream size (receiver produces ~45/s)",
              [("sentences/s", [int(r["sentences"]) for r in bulk],
                [float(r["sentences_per_sec"]) for r in bulk], ACCENT)],
              "sentences processed", "sentences / second", xs_log=True)

    # Samples at or after this instant are contaminated by interactive AR testing on the
    # same device and are excluded, exactly as scripts/bench/soakstat.py excludes them.
    # Plotting them would show a 700 MB spike that is the operator, not the application.
    SOAK_CUT = "2026-11-30T06:10:00Z"

    for name, fn in (("soak", "gnss_soak.csv"), ("soak-part1", "gnss_soak_part1.csv")):
        s = [r for r in rows(os.path.join(S, fn)) if r.get("pss_kb")]
        dropped = len([r for r in s if (r.get("iso") or "") >= SOAK_CUT])
        s = [r for r in s if (r.get("iso") or "") < SOAK_CUT]
        # Two samplers wrote the same file at offset times; key on uptime_s so the series
        # is denser rather than duplicated, and plot REAL elapsed minutes, not row index.
        seen, uniq = set(), []
        for r in s:
            k = r.get("uptime_s")
            if k in seen:
                continue
            seen.add(k)
            uniq.append(r)
        s = sorted(uniq, key=lambda r: float(r.get("uptime_s") or 0))
        if len(s) > 2:
            t0 = float(s[0].get("uptime_s") or 0)
            mins = [(float(r.get("uptime_s") or 0) - t0) / 60.0 for r in s]
            note = f", {dropped} contaminated excluded" if dropped else ""
            chart(os.path.join(O, f"{name}-memory.svg"),
                  f"Non-AR soak: memory over {mins[-1]:.0f} min "
                  f"({len(s)} samples{note})",
                  [("PSS MB", mins, [int(r["pss_kb"]) / 1024 for r in s], ACCENT),
                   ("native MB", mins, [int(r["native_kb"]) / 1024 for r in s], ACCENT2)],
                  "minutes elapsed", "MB")
            chart(os.path.join(O, f"{name}-threads.svg"),
                  f"Non-AR soak: thread count over {mins[-1]:.0f} min",
                  [("threads", mins, [int(r["threads"]) for r in s], ACCENT)],
                  "minutes elapsed", "threads")

    # ---- AR soak (N-12): native heap growth inside ONE AR session, both builds.
    # Each run is truncated at its first pid change: a package replacement kills the
    # process, and the 120-min run contains two processes (AR until 04:03, then a
    # restarted one on Home). Plotting across that boundary would draw a 340 MB cliff
    # that is a process restart, not a measurement. x is minutes since each run's
    # first sample, so the two runs overlay despite starting hours apart.
    AR_RUNS = [("ar_soak_120_fix1", "fix 1b24c48e", ACCENT),
               ("ar_soak_30_fix2",  "main e565a5a5", ACCENT2)]
    series = []
    for d, label, colour in AR_RUNS:
        rs = [r for r in rows(os.path.join(S, d, "metrics.csv"))
              if (r.get("label") or "").startswith("soak_t")]
        if len(rs) < 3:
            continue
        pid0 = rs[0]["pid"]
        seg = []
        for r in rs:
            if r["pid"] != pid0:
                break
            seg.append(r)
        if len(seg) < 3:
            continue

        def _m(r):
            h, m, sec = r["iso"].split("T")[1].split(":")
            return int(h) * 60 + int(m) + int(sec) / 60.0

        t0 = _m(seg[0])
        series.append((f"{label} ({_m(seg[-1]) - t0:.0f} min)",
                       [_m(r) - t0 for r in seg],
                       [int(r["native_heap_kb"]) / 1024 for r in seg],
                       colour))
    if series:
        chart(os.path.join(O, "ar-soak-native.svg"),
              "Continuous AR: native heap climbs ~20 MB/h on both builds (N-12)",
              series, "minutes in AR", "native heap MB")

if __name__ == "__main__":
    main()
