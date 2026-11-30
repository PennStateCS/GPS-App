#!/usr/bin/env python3
"""A/B comparison of AR enter/leave runs, with an exact Mann-Whitney U test.

Reads the run directories under $BENCH_OUT that summarize.py also reads, groups them into
arms, and reports median, range and an exact two-sided Mann-Whitney p for each metric.

The point of the exact test is honesty about what three repetitions per arm can prove: with
n = 3 in each arm the smallest attainable two-sided p is 0.10, so the test can never certify
significance at 0.05 however large the effect. Non-overlapping ranges and the ratio of
medians are the evidence; the p-value is reported so nobody has to take that on trust.

  BENCH_OUT=... python abstat.py
"""
from __future__ import annotations
import io, itertools, os, re, statistics as st
from summarize import OUT, read_rows, reduce_ar_run, arm_of

METRICS = [("native_growth_kb", 1024.0, "native growth", "MB"),
           ("pss_growth_kb", 1024.0, "PSS growth", "MB"),
           ("thread_growth", 1.0, "thread growth", "")]


def mannwhitney_exact(a, b):
    """Exact two-sided Mann-Whitney p by enumerating all label assignments."""
    n, m = len(a), len(b)
    if n == 0 or m == 0:
        return None, None
    def U(x, y):
        return sum((1.0 if xi > yj else 0.5 if xi == yj else 0.0) for xi in x for yj in y)
    u_obs = U(a, b)
    pool = list(a) + list(b)
    stats = []
    for idx in itertools.combinations(range(n + m), n):
        g1 = [pool[i] for i in idx]
        g2 = [pool[i] for i in range(n + m) if i not in idx]
        stats.append(U(g1, g2))
    centre = n * m / 2.0
    extreme = sum(1 for s in stats if abs(s - centre) >= abs(u_obs - centre))
    return u_obs, extreme / len(stats)


def main():
    arms = {}
    for name in sorted(os.listdir(OUT)):
        d = os.path.join(OUT, name)
        if not os.path.isdir(d):
            continue
        red = reduce_ar_run(read_rows(d))
        if red:
            arms.setdefault(arm_of(name), []).append((name, red))
    if len(arms) < 2:
        print("need two arms, found:", list(arms)); return

    (an, ai), (bn, bi) = sorted(arms.items())[:2]
    print(f"arm {an}: n={len(ai)}    arm {bn}: n={len(bi)}")
    smallest = mannwhitney_exact([0] * len(ai), [1] * len(bi))[1]
    print(f"smallest attainable two-sided p at these sizes: {smallest:.3f}\n")
    print(f"{'metric':<16}{an+' median':>14}{an+' range':>18}"
          f"{bn+' median':>14}{bn+' range':>18}{'ratio':>8}{'MW p':>8}{'overlap':>9}")
    for key, scale, label, unit in METRICS:
        av = sorted(r[key] / scale for _, r in ai if r.get(key) is not None)
        bv = sorted(r[key] / scale for _, r in bi if r.get(key) is not None)
        if not av or not bv:
            continue
        _, p = mannwhitney_exact(av, bv)
        ratio = (st.median(av) / st.median(bv)) if st.median(bv) else float("nan")
        overlap = not (max(av) < min(bv) or max(bv) < min(av))
        print(f"{label:<16}{st.median(av):>14.1f}"
              f"{('%.1f to %.1f' % (min(av), max(av))):>18}{st.median(bv):>14.1f}"
              f"{('%.1f to %.1f' % (min(bv), max(bv))):>18}"
              f"{ratio:>8.1f}{p:>8.3f}{('YES' if overlap else 'no'):>9}")
    print("\nper run:")
    for arm, items in sorted(arms.items()):
        for name, r in sorted(items):
            print(f"  {name:<26} native+{(r['native_growth_kb'] or 0)/1024:6.1f}MB "
                  f"PSS{(r['pss_growth_kb'] or 0)/1024:+7.1f}MB thr+{r['thread_growth']:>3}")


if __name__ == "__main__":
    main()
