#!/usr/bin/env python3
"""Regression analysis of a non-AR soak CSV, with contamination exclusion.

The overnight soak dataset was polluted by interactive AR testing on the same device, so a
naive fit over every sample reports a leak that does not exist (+289.7 MB/h). This script
makes the exclusion explicit and reproducible rather than hand-waved:

  * samples at or after --cut (an ISO timestamp) are dropped as contaminated,
  * the first --warmup minutes are dropped as startup settling,
  * duplicate samples are removed by keying on uptime_s, because two samplers wrote the
    same file at offset times (which makes the series denser, not duplicated),
  * each metric gets an ordinary least-squares slope per hour with a 95 % CI, and is called
    significant only when |slope| exceeds that CI.

  python soakstat.py gnss_soak.csv
  python soakstat.py gnss_soak.csv --cut 2026-11-30T06:10:00Z --warmup 3
"""
from __future__ import annotations
import argparse, csv, io, math

METRICS = [("pss_kb", 1024.0, "total PSS", "MB"), ("native_kb", 1024.0, "native heap", "MB"),
           ("java_kb", 1024.0, "java heap", "MB"), ("gfx_kb", 1024.0, "graphics", "MB"),
           ("threads", 1.0, "threads", "")]


def regress(points):
    """OLS slope with a 95 % CI, for points of (hours, value)."""
    n = len(points)
    if n < 3:
        return None
    mx = sum(x for x, _ in points) / n
    my = sum(y for _, y in points) / n
    sxx = sum((x - mx) ** 2 for x, _ in points)
    if sxx == 0:
        return None
    slope = sum((x - mx) * (y - my) for x, y in points) / sxx
    icept = my - slope * mx
    resid = [y - (icept + slope * x) for x, y in points]
    s2 = sum(r * r for r in resid) / (n - 2)
    ci = 1.96 * math.sqrt(s2 / sxx)
    ys = [y for _, y in points]
    return slope, ci, min(ys), max(ys), n


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("csv_path")
    ap.add_argument("--cut", default="2026-11-30T06:10:00Z",
                    help="drop samples at or after this ISO instant (device interaction began)")
    ap.add_argument("--warmup", type=float, default=3.0, help="minutes of startup to drop")
    a = ap.parse_args()

    rows = list(csv.DictReader(io.open(a.csv_path, encoding="utf-8")))
    clean = [r for r in rows if (r.get("iso") or "") < a.cut]
    print(f"{len(rows)} samples; {len(rows) - len(clean)} dropped at/after {a.cut}")

    seen, uniq = set(), []
    for r in clean:
        k = r.get("uptime_s")
        if k in seen:
            continue
        seen.add(k)
        uniq.append(r)
    uniq.sort(key=lambda r: float(r["uptime_s"]))
    t0 = float(uniq[0]["uptime_s"])
    print(f"{len(uniq)} unique clean samples over "
          f"{(float(uniq[-1]['uptime_s']) - t0) / 60.0:.1f} min")

    use = [r for r in uniq if (float(r["uptime_s"]) - t0) / 60.0 >= a.warmup]
    span = (float(use[-1]["uptime_s"]) - float(use[0]["uptime_s"])) / 60.0
    print(f"after {a.warmup:g}-min warm-up exclusion: n={len(use)} over {span:.1f} min\n")

    print(f"{'metric':<12}{'slope/h':>10}{'95% CI':>10}{'min':>8}{'max':>8}{'significant':>13}")
    for key, scale, label, unit in METRICS:
        if key not in rows[0]:
            print(f"{label:<12}{'(column absent)':>49}")
            continue
        out = regress([((float(r["uptime_s"]) - t0) / 3600.0, int(r[key]) / scale) for r in use])
        if not out:
            continue
        slope, ci, lo, hi, n = out
        print(f"{label:<12}{slope:>+10.2f}{ci:>10.2f}{lo:>8.0f}{hi:>8.0f}"
              f"{('yes' if abs(slope) > ci else 'no'):>13}")
    print("\nA slope is called significant only when |slope| > its 95 % CI. A significant slope "
          "that is\ntiny relative to the observed range is not evidence of a leak.")


if __name__ == "__main__":
    main()
