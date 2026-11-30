# GeoKit computational baseline

Status: **COMPLETED** (2026-11-30 00:11 EST)

Desktop JVM, `geokit-core`. Harness: `CoreComputationBenchmark.kt`, skipped unless
`BENCH_CORE_OUT` is set. 100,000 deterministic points spread over the conterminous US — the app's
working area — with JIT warm-up before every timed loop.

Accuracy is checked in the same run as speed, deliberately: the brief is explicit that an incorrect
implementation must not be optimised, and a transform that drifts is worse than a slow one. Both
checks are assertions, so the benchmark fails rather than reporting a fast but wrong result.

| operation | ops/s | ns/op | n | accuracy |
|---|---:|---:|---:|---|
| `Utm.forward` | 1,164,673 | 859 | 100,000 | round-trip worst error **9.62 × 10⁻⁸ m** over 20,000 points |
| `Utm.inverse` | 531,662 | 1,881 | 50,000 | — |
| `Geodesic.distanceM` | 201,266 | 4,969 | 20,000 | symmetry \|d(a,b) − d(b,a)\| = **0.00** |
| `Geodesic.initialBearingDeg` | 310,728 | 3,218 | 20,000 | — |
| `Geodesic.northEastDeltaM` | 372,248 | 2,686 | 20,000 | — |

## Reading

**Accuracy is excellent.** UTM forward→inverse round-trips to within **96 nanometres** at worst
across 20,000 points spanning the country. That is twelve orders of magnitude below any surveying
tolerance and effectively double-precision round-off. Geodesic distance is exactly symmetric —
`d(a,b) − d(b,a)` is bit-zero, not merely small — which is the expected behaviour of a correct
Karney implementation and a useful canary against an accidental small-angle approximation.

**Speed is not a concern anywhere.** The slowest operation, `Geodesic.distanceM` at 5 µs, is
iterative by nature (Karney's method). Even so, the app would have to perform 200,000 geodesic
distances per second to saturate one desktop core. Realistic workloads are a handful per screen
update. UTM projection at 859 ns is effectively free.

**Nothing here warrants optimisation.** Per §22 of the brief, optimisation effort should go where
measurements point, and these measurements point away from the coordinate layer entirely. The
geometry index (see `geometry-index-performance.md`) and the AR resource lifecycle are where the
cost actually is.

## Limitations

Desktop JVM (HotSpot), not Android ART — the ratios between operations should hold but the absolute
numbers will not. State Plane, geoid interpolation, epoch-dependent datum transforms and the
reference-frame pipeline were **not** benchmarked; only UTM and the geodesic primitives were. No
JMH: timing is a warmed loop over a fixed point set, which is adequate for operations in the
hundreds-of-nanoseconds range and above but would not be trustworthy for anything faster.
Allocation rates and GC pressure were not measured.
