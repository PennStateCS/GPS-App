# Geometry index and picking benchmark

Status: **COMPLETED_WITH_FINDINGS** (2026-11-30 00:05 EST)

Desktop JVM, against the real `geokit-models` code (`GlbMeshReader` → `MeshSpatialIndex`), over 14
deterministic synthetic GLB models spanning 18 → 1,002,528 triangles. This is the first time the
geometry pipeline has been measured at realistic sizes: the tablet holds only a 12-triangle cube.

- Generator: `scripts/bench/make_glb.py` (committed; the `.glb` outputs are not).
- Harness: `GeometryBenchmark.kt` in `geokit-models` test sources, skipped unless
  `BENCH_MODELS_DIR` is set, so ordinary runs and CI are unaffected.
- Every model's reported triangle/vertex counts are the **actual** counts written, read back from
  the file, not the generator's requested values.

## Results

| model | triangles | build ms | retained kB | median µs | p99 µs | brute-force agreement |
|---|---:|---:|---:|---:|---:|---|
| tiny | 18 | 8 | 5 | 2.3 | 14.5 | 12/12 |
| small | 1,058 | 4 | 30 | 2.2 | 8.5 | 12/12 |
| small_medium | 10,082 | 12 | 311 | 2.3 | 5.6 | 12/12 |
| medium | 50,562 | 38 | 1,285 | 3.2 | 7.8 | 12/12 |
| scatter (disjoint boxes) | 60,000 | 34 | 1,322 | 3.3 | 17.3 | 12/12 |
| medium_large | 100,352 | 65 | 2,567 | 2.7 | 7.0 | 12/12 |
| far (origin 500 km away) | 100,352 | 38 | 2,569 | 2.8 | 7.7 | 12/12 |
| terrain (varied height) | 100,352 | 29 | 2,570 | 2.8 | 7.2 | 12/12 |
| budget_a | 150,152 | 46 | 5,387 | 3.0 | 8.3 | 12/12 |
| budget_b | 175,232 | 50 | 5,381 | 2.8 | 6.9 | 12/12 |
| large | 200,978 | 56 | 5,381 | 3.0 | 7.4 | 12/12 |
| very_large | 301,088 | 94 | 10,764 | 3.0 | 7.5 | 12/12 |
| extreme_a | 500,000 | 147 | 10,800 | 3.7 | 10.1 | 12/12 |
| extreme_b | 1,002,528 | 312 | 21,531 | 3.8 | 9.2 | 12/12 |

10,000 rays per model (2,000 above 250 k triangles), 90 % aimed through the mesh and 10 % deliberate
misses, after a 500-query warm-up. Memory is a `Runtime` used-bytes delta around construction with
GC settling either side.

## What this shows

**Picking scales. The index is doing its job.** Median query time is 2.2–3.8 µs across five orders
of magnitude of triangle count, and p99 stays under ~10 µs except for the deliberately awkward
`scatter` model (17.3 µs, many disjoint boxes). A 1,002,528-triangle model is queried as fast as a
1,058-triangle one. Nothing here suggests picking is a bottleneck at any size the app would accept.

**Construction is fast and close to linear.** 312 ms for 1M triangles, ~50 ms at the current
admission ceiling. The BVH precomputation reviewed earlier in `MeshSpatialIndex` is not a
performance problem.

**Exactness holds everywhere.** Every model agreed with a brute-force scan of all triangles on all
sampled rays, including the 500 km-offset model (`far`), which is the case most likely to expose
float32 or precision trouble. A fast index that returned the wrong triangle would be useless for
survey picking; it does not.

## Finding G-1 — the geometry budget's cost model is 3–5× pessimistic

**Medium severity. Not a correctness defect; it needlessly limits model complexity.**

`GeometryIndexBudget.estimate(v,t) = 1 MiB + 32·v + 96·t`. Against measured retained memory:

| model | vertices | triangles | estimate | **measured** | over-estimate |
|---|---:|---:|---:|---:|---:|
| budget_a | 75,625 | 150,152 | 17.9 MB | **5.4 MB** | 3.3× |
| very_large | 151,321 | 301,088 | 35.9 MB | **10.8 MB** | 3.3× |
| extreme_b | 502,681 | 1,002,528 | 113.3 MB | **21.5 MB** | 5.3× |

The practical consequence on the tablet: the budget is 32 MiB (256 MiB heap ÷ 8), so `buildLimits`
admits about **171 k triangles**. The measurements say a 1 M-triangle index actually retains about
**21.5 MB**, which fits inside that same 32 MiB budget with room to spare. The app is refusing
models roughly 5× smaller than it could index.

**Caveats, which matter before anyone acts on this.** These are desktop JVM numbers. Android ART
object layout, alignment and the absence of certain JIT optimisations can change retained size, and
a `Runtime` used-bytes delta is an approximation rather than an exact retained-size measurement.
The 96 bytes/triangle figure also looks like a deliberate safety margin rather than an error. So the
right next step is to measure retained index size **on the device** before changing any constant —
not to widen the budget on the strength of desktop numbers.

Recommended follow-up, in order: (1) instrument retained index bytes on-device for two or three
tiers; (2) if the device confirms the ratio, re-derive the per-triangle constant from measurement
and keep an explicit margin; (3) re-run this benchmark and the admission tests. Do not simply raise
the budget — the estimate is what protects the heap.

## Not covered

No device-side geometry measurements (that needs the models imported into the app, which was not
done — the import workflow is off-limits and the tablet holds real field data). No textured-model
variants. No concurrent-construction or eviction tests. `nearestPoint` and the snapping queries were
not benchmarked separately; only `firstHit` was.
