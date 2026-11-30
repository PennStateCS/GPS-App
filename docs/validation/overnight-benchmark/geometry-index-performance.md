# Geometry index and picking benchmark

Status: **COMPLETED_WITH_FINDINGS** (2026-11-30 00:05 EST)

Desktop JVM, against the real `geokit-models` code (`GlbMeshReader` → `MeshSpatialIndex`), over 14
deterministic synthetic GLB models spanning 18 → 1,002,528 triangles. This is the first time the
geometry pipeline has been measured at realistic sizes through the normal model path: the user's
model library holds only a 12-triangle cube. (The APK does ship a 300,000-triangle test-anchor
asset, `pin.glb`, but `preflight` excludes test assets from geometry indexing by design, so it
never exercises this pipeline — see N-11.)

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
(These are synthetic models; see G-4 for the real asset, which is 3–6× slower and still far inside
a frame.)

**Construction is fast and close to linear.** 312 ms for 1M triangles, ~50 ms at the current
admission ceiling. The BVH precomputation reviewed earlier in `MeshSpatialIndex` is not a
performance problem.

**Exactness holds everywhere.** Every model agreed with a brute-force scan of all triangles on all
sampled rays, including the 500 km-offset model (`far`), which is the case most likely to expose
float32 or precision trouble. A fast index that returned the wrong triangle would be useless for
survey picking; it does not.

## Finding G-1 — the geometry budget's cost model is ~2–2.5× pessimistic

**Medium severity. Not a correctness defect; it needlessly limits model complexity.**

`GeometryIndexBudget.estimate(v,t) = 1 MiB + 32·v + 96·t`, documented as covering "packed XYZ,
faces, permutation and generous BVH/object overhead". So the honest comparison is against the mesh
**plus** the index, not the index alone. Mesh cost is computed exactly from the shipped layout
(`TriangleMesh` holds `DoubleArray` xyz and `IntArray` faces: 24 B/vertex + 12 B/triangle).

| model | vertices | triangles | mesh | index (measured) | total | estimate | over |
|---|---:|---:|---:|---:|---:|---:|---:|
| medium | 25,600 | 50,562 | 1.2 MB | 1.3 MB | 2.4 MB | 6.4 MB | 2.6× |
| medium_large | 50,625 | 100,352 | 2.3 MB | 2.5 MB | 4.8 MB | 11.7 MB | 2.4× |
| budget_a | 75,625 | 150,152 | 3.4 MB | 5.3 MB | 8.7 MB | 17.1 MB | **2.0×** |
| large | 101,124 | 200,978 | 4.6 MB | 5.3 MB | 9.9 MB | 22.5 MB | 2.3× |
| very_large | 151,321 | 301,088 | 6.9 MB | 10.5 MB | 17.4 MB | 33.2 MB | 1.9× |
| extreme_b | 502,681 | 1,002,528 | 23.0 MB | 21.0 MB | 44.0 MB | 108.1 MB | 2.5× |

(Below ~10 k triangles the fixed 1 MiB term dominates and the ratio is meaningless — 184× at 18
triangles. The ratio is only informative in the range the budget actually gates.)

**An analytical cross-check corroborates the measurement.** `MeshSpatialIndex` retains an
`IntArray(triangleCount)` permutation plus a node tree; with `leafSize = 16` that is ~2·⌈t/16⌉
nodes, each a `Node` + `MeshBox` + two `MeshPoint` ≈ 160 B with object headers. For 1,002,528
triangles that predicts ~125,316 nodes → **22.9 MB**, against **21.5 MB** measured. The agreement
means the `Runtime`-delta measurement is sound rather than an artefact.

**Practical consequence on the tablet.** The budget is 32 MiB (256 MiB heap ÷ 8), so `buildLimits`
admits about **171 k triangles**. At the measured ~2× over-estimate, the real cost at that ceiling
is roughly 9–10 MB against a 32 MiB budget. A model of roughly **350–400 k triangles** would fit
the budget in reality while being refused today.

**Caveats, which matter before anyone acts on this.** These are desktop JVM numbers. Android ART
object layout and alignment differ, and a `Runtime` used-bytes delta is an approximation. The
96 B/triangle figure is plainly a deliberate safety margin rather than an arithmetic error, and the
margin also absorbs the *transient* 72 B/triangle BVH scratch that `buildEstimate` adds separately.
A 2× margin on a heap-protection estimate is defensible engineering, not obviously a bug.

Recommended follow-up, in order: (1) instrument retained index bytes **on the device** for two or
three tiers; (2) only if ART confirms the ratio, re-derive the per-triangle constant from
measurement while keeping an explicit, documented margin; (3) re-run this benchmark and the
admission tests. Do not simply raise the budget — the estimate is what protects a 256 MiB heap, and
being wrong in the other direction causes OOM rather than a refused index.

## Second stage: surface snapping and concurrent construction

`GeometryCapacityBenchmark.kt`, same models. `firstHit` (ray casting) was covered above;
registration correspondence also uses `nearestPoint` (surface snapping), which traverses
differently.

| model | triangles | nearest median µs | p95 µs | p99 µs | 4× build serial | 4× build parallel | speedup |
|---|---:|---:|---:|---:|---:|---:|---:|
| small | 1,058 | 15.3 | 46.8 | 72.5 | 6 ms | 15 ms | 0.45 |
| small_medium | 10,082 | 6.5 | 12.8 | 15.0 | 37 ms | 62 ms | 0.59 |
| medium | 50,562 | 7.5 | 14.8 | 16.5 | 62 ms | 216 ms | 0.29 |
| scatter | 60,000 | 18.8 | 39.2 | 53.2 | 154 ms | 336 ms | 0.46 |
| medium_large (flat) | 100,352 | 7.5 | 15.2 | 16.8 | 117 ms | 518 ms | 0.23 |
| far (flat, 500 km offset) | 100,352 | 8.7 | 17.2 | 26.5 | 122 ms | 585 ms | 0.21 |
| **terrain (varied height)** | 100,352 | **58.4** | **228.2** | **414.5** | 108 ms | 479 ms | 0.22 |
| budget_a | 150,152 | 6.1 | 11.5 | 13.0 | 181 ms | 743 ms | 0.24 |
| large | 200,978 | 7.5 | 14.6 | 16.5 | 219 ms | 1042 ms | 0.21 |
| very_large | 301,088 | 5.8 | 11.2 | 14.2 | 374 ms | 1741 ms | 0.21 |
| extreme_b | 1,002,528 | 10.0 | 19.0 | 20.8 | 1318 ms | 2399 ms | 0.55 |

### Finding G-2 — snapping cost depends on geometry *shape*, not just triangle count

`terrain` and `medium_large` have **identical topology and triangle count** — 100,352 triangles,
same grid — and differ only in that terrain has varied height. `nearestPoint` is **8× slower at the
median and 25× slower at p99** on the terrain model (58.4 / 414.5 µs vs 7.5 / 16.8 µs).

The flat grids are a degenerate case: with every vertex at y = 0, the nearest surface point is
almost directly beneath the probe and the traversal prunes immediately. Real terrain destroys that,
and the search has to descend many more nodes. `scatter` shows the same effect more mildly
(18.8 µs).

**This corrects an impression from the first-stage results.** Ray casting (`firstHit`) *is* flat
with model size and shape — terrain measured 2.8 µs there, the same as the flat grid. It is
specifically surface snapping that degrades, and the flat synthetic grids flatter it. 414 µs at p99
is still comfortable for an interactive snap, but it is 25× the figure the flat models suggest, and
anyone sizing a budget from the flat numbers would be misled.

Realistic terrain is the geometry surveyors actually use, so the terrain figures are the ones to
quote for snapping.

### Finding G-3 — concurrent index construction is counterproductive (confirms the current design)

Four indexes built **in parallel are consistently slower than four built sequentially**, speedup
0.18–0.59 across every model. At 200 k triangles, four parallel builds took 1042 ms against 219 ms
serial — nearly 5× worse.

The likely cause is the per-build scratch allocation (72 B/triangle) plus the node tree competing
for memory bandwidth and provoking GC; four concurrent 1 M-triangle builds would ask for ~288 MB of
scratch at once.

This **validates an existing design decision**: `ArFilamentRenderer` serialises geometry builds
behind `geometryBuildSemaphore` with a single permit. The measurements say that is not a
conservative bottleneck to be relaxed later — parallelising it would make things worse. Worth
recording so nobody "optimises" it.

## Third stage: validation against the application's own asset

Everything above used **synthetic** models from `make_glb.py`. That is a real weakness: synthetic
grids are regular, axis-aligned and uniformly dense, which is the best case for a BVH. The APK
turns out to ship a realistic model — `assets/model_images/pin.glb`, a Blender export at
**300,000 triangles / 163,492 vertices** with 5.4 MiB of embedded PNG textures, which
`TestAnchorController` extracts to internal storage as the AR test anchor. It was pulled from the
tablet (byte-identical, sha256 `cf4524ca…`) and run through the same harness.

| | real `pin.glb` | synthetic, same tri count | ratio |
|---|---:|---:|---:|
| triangles / vertices | 300,000 / 163,492 | 301,088 / 151,321 | — |
| file bytes | 14,544,496 | 7,245,656 | 2.0× |
| read | **115.8 ms** | 5.5 ms | **21×** |
| index build | **244.3 ms** | 93.7 ms | 2.6× |
| index retained | 10.5 MiB | 10.5 MiB | 1.00× |
| build peak | 33.6 MiB | 45.0 MiB | 0.75× |
| pick median | **9.3 µs** | 3.0 µs | **3.1×** |
| pick p99 | **46.4 µs** | 7.5 µs | **6.2×** |
| brute-force agreement | 12/12 exact | 12/12 exact | — |

### Finding G-4 — synthetic grids understate real-asset picking cost by 3–6×

The headline claim from the synthetic sweep — *picking is 2–4 µs at any triangle count* — is
**insensitive to size but sensitive to geometry character**, and the synthetic figure is optimistic.
On the real asset the median is 9.3 µs and the p99 is 46.4 µs.

The synthetic data already contained the hint: `bench_scatter_60000`, the only deliberately
irregular model, has a p99 of 17.3 µs against ~7 µs for every grid of comparable size. Irregular,
clustered geometry produces a worse-balanced BVH and deeper traversal. The real asset is further
along that same axis, and this mirrors **G-2**, where snapping cost tracked geometry shape rather
than triangle count.

**This does not change any conclusion about adequacy.** 46 µs at the p99 is still far inside a
16.7 ms frame — roughly 350 picks per frame — so picking remains a non-issue for this application.
What it changes is the *provenance* of the number: anything quoted from the synthetic sweep should
be read as a lower bound, not as a prediction for field models.

Read cost is the larger practical gap: **115.8 ms versus 5.5 ms**, mostly because the real file
carries 5.4 MiB of embedded textures that the mesh reader must skip past, and its accessor layout is
less trivial than a generated one. That is on the model-open path, not the picking path.

### G-1 confirmed on real geometry

The cost model's pessimism was measured on synthetic models only. `TriangleMesh` stores 24 B per
vertex (`DoubleArray`) and 12 B per triangle (`IntArray`), so the true retained total is computable
exactly rather than estimated:

| | vertices | triangles | mesh | index | **actual** | estimate | ratio |
|---|---:|---:|---:|---:|---:|---:|---:|
| real `pin.glb` | 163,492 | 300,000 | 7.2 MiB | 10.5 MiB | **17.7 MiB** | 33.5 MiB | **1.89×** |
| synthetic, same size | 151,321 | 301,088 | 6.9 MiB | 10.5 MiB | **17.4 MiB** | 33.2 MiB | **1.90×** |

Across all fourteen synthetic models the ratio is **1.90–2.67× for anything at or above 50,000
triangles** (median 2.46×), rising only for very small meshes where the formula's flat 1 MiB floor
dominates — at 18 triangles the "ratio" is 184×, which reflects the floor, not pessimism. The real
asset sits at the bottom of that band at 1.89×.

So **G-1 holds on real geometry**: the published figure of ~2–2.5× is accurate, and it is not an
artefact of synthetic models.

## Not covered

No device-side geometry measurements (that needs the models imported into the app, which was not
done — the import workflow is off-limits and the tablet holds real field data). No textured-model
variants. No concurrent-construction or eviction tests. `nearestPoint` and the snapping queries were
not benchmarked separately; only `firstHit` was.
