# Defect register — overnight benchmark

Findings from the overnight run only. Branch-audit defects D-1…D-13 are in
`../ar-model-stabilization-final.md`; benchmark findings B-1…B-3 from the first device session are
in `../device-memory-benchmark.md`.

Confirmed = reproduced and measured. Suspected = reasoned from code or a single observation.

---

## N-1 — Filament material provider never destroyed — **Confirmed, FIXED**

| | |
|---|---|
| Severity | **High** |
| Component | `ui/openinar/ArFilamentRenderer.kt` |
| On `main`? | **Yes** — pre-existing, not a regression |
| User impact | Native memory grows ~6 MB per AR screen visit, permanently |
| Surveying accuracy | None |

**Root cause.** `AssetLoader` takes a `MaterialProvider` as a constructor argument but does not own
it — `AssetLoader.destroy()` calls only `nDestroyAssetLoader`. Verified against the gltfio 1.81.0
AAR, where `UbershaderProvider` exposes `destroy()`, `destroyMaterials()` and `getNativeObject()`.
The provider was constructed inline, never retained, never destroyed.

**Reproduction.** Five AR enter/leave cycles; compare native heap at each `ar_out` snapshot.

**Correction.** Commit `1b24c48e` on `fix/filament-material-provider-leak`. Retained in a field,
tracked as `MATERIAL_PROVIDER`, released after the asset loader and before the engine (Filament's
own `ModelViewer` order), with `destroy()` attempted even if `destroyMaterials()` throws.

**Before/after — confirmed over three repetitions per arm.** Native heap growth over five cycles:
`main` **27.3 MB** (range 23.9–29.5) vs branch tip **4.3 MB** (range 2.4–5.4) — **−84 %**, a factor
of 6.3, with ranges never within 18 MB of each other, reproduced in all three pairs. Thread growth
unchanged (medians 22 and 22, p = 1.000), as a Filament-side fix should leave an ARCore thread leak
alone.

Three qualifications, all expanded in `ar-memory-leak.md`: the **PSS half of the earlier claim
(−46 %) is withdrawn** because PSS varies ~44 MB within a single arm and the arms overlap;
**significance is not claimed**, since n = 3 per arm puts the smallest attainable two-sided
Mann-Whitney p at 0.100 and the result sits on that floor; and the comparison spans **the whole
branch**, not this commit alone — the only data isolating this commit remains the earlier single run
(25.8 → 11.0 MB native).

**Regression test.** None added; the resource is native and not observable from a JVM unit test.
A `NativeResourceTracker` invariant test (every resource created is released on teardown) would
cover this class of defect and is recommended.

**Remaining uncertainty.** **~4.3 MB per five cycles** (~0.9 MB/visit) still unattributed after the
fix — the fix arm's median across three repeats, range 2.4–5.4 MB. An earlier single run put this at
~11 MB; the repeats supersede it. Attribution needs `heapprofd`, unavailable in this session.

---

## N-2 — ARCore Geospatial gRPC executor leaked per session — **Confirmed, NOT FIXABLE in-app**

| | |
|---|---|
| Severity | **Medium** (threads only; no OOM path on this hardware) |
| Component | Google Play Services for AR 1.57.262640293 — **not application code** |
| On `main`? | Yes |
| User impact | ~4–5 threads retained per AR visit, permanently |

**Root cause.** `com.google.geo.ar.lib.ArcoreGrpcClient.t2Channel` is handed an
`Executors.newFixedThreadPool(4)`. `Session.close()` disposes the channel but never shuts the
executor down; keep-alive is 0, so workers never exit. After close its only referrers are its own
worker threads and a `FinalizerReference`, so nothing can call `shutdown()` —
unreachable and unstoppable from app code.

**Evidence.** JDWP/JDI referrer walk; see `thread-retention.md`.

**Correction.** None possible in this application. Remedy is ARCore `Session` reuse across visits
(untested, risks anchoring correctness). **Reported upstream: [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808)** (2026-11-30, open, no maintainer response yet).

---

## N-3 — Geometry budget cost model ~2–2.5× pessimistic — **Confirmed (desktop, synthetic *and* real geometry), action deferred**

| | |
|---|---|
| Severity | **Medium** |
| Component | `ui/openinar/GeometryIndexBudget.kt` |
| On `main`? | Yes |
| User impact | Models are refused an exact-picking index at roughly half the complexity the budget could actually hold |
| Surveying accuracy | None directly — but exact picking, snapping and registration are unavailable on a refused model |

**Measured.** Estimate vs measured mesh+index: 2.0× at 150 k triangles, 2.5× at 1 M. Corroborated
by an analytical model of the node tree (22.9 MB predicted vs 21.5 MB measured).

**Consequence on this tablet.** Admission ceiling 171,685 triangles / 114,457 vertices; real cost
at that ceiling ~8.7 MB against a 32 MiB budget.

**Correction.** **Deliberately not made.** These are desktop JVM figures; ART layout differs, and
the margin also absorbs the transient BVH scratch. Being wrong in the other direction causes OOM,
not a refused index. Requires on-device measurement first.

---

## N-4 — Surface snapping degrades sharply on non-planar geometry — **Confirmed, informational**

| | |
|---|---|
| Severity | **Low / Informational** |
| Component | `geokit-models` `MeshSpatialIndex.nearestPoint` |
| On `main`? | Yes — inherent to the algorithm |
| User impact | Snap latency 58 µs median / 415 µs p99 on realistic terrain vs 7.5 / 17 µs on a flat grid |

Two models with **identical topology and triangle count** differing only in height variation
measured 8× apart at the median and 25× at p99. Still comfortably interactive; recorded because
anyone sizing from flat synthetic models would badly underestimate. Ray casting is unaffected.

---

## N-5 — Concurrent geometry construction is counterproductive — **Confirmed, no action needed**

Four indexes built in parallel are 0.18–0.59× the speed of four built serially. This **validates**
the existing single-permit `geometryBuildSemaphore`. Recorded so the serialisation is not later
"optimised" away.

---

## N-6 — `startVpsCheck()` discards its future; callback captures the fragment — **Confirmed, not fixed**

| | |
|---|---|
| Severity | **Low** |
| Component | `ui/openinar/OpenInARFragment.kt:510` |
| User impact | At most one retained request per AR visit; **not** the cause of the measured leak |

Hygiene fix available: hold the future and cancel it in `onDestroyView`, following the existing
`pendingTerrainAnchors` pattern (lines 244–252). Not done because it is not the leak and the AR
file was already being changed for N-1; bundling an unmeasured change would have confounded the
A/B.

---

## N-7 — No coordination between async session close and the next session construction — **Suspected, no effect measured**

`onDestroyView` nulls the session then closes it asynchronously; nothing prevents the next AR
screen constructing a `Session` while the previous is still closing, and nothing logs close
completion. Fast re-entry (~3 s) measured the same +5 threads/cycle as a 10 s gap, so no effect was
demonstrated. Worth instrumenting close-start/close-complete with session ids regardless.

---

## N-8 — `DataSettingsControllerTest` is flaky — **Confirmed, not a product defect**

Robolectric `ShadowActivityThread` NPE under full-suite load; passes in isolation, and the same
suite passed 2363/0 earlier. Test-infrastructure flake, recorded so it is not mistaken for a
regression from N-1.

---

## N-9 — Coordinate list, bounds and nearest queries are O(n) — **Confirmed (desktop), forward-looking**

| | |
|---|---|
| Severity | **Medium** (scaling cliff; no present impact) |
| Component | `data/local/db` coordinate DAO |
| On `main`? | **Yes** — pre-existing |
| User impact | None today (device holds **6** coordinates). At tens of thousands of points the coordinate list and map load take ~1 s, and `observeAll` re-pays it on every insert during a capture session. |
| Surveying accuracy | **None** — this is latency only; no result changes |

**Root cause.** `getAllCoordinatesList`, `observeAll`, `getWithinBBox` and `getNearest` are full
scans. For `getWithinBBox` this is **deliberate and documented in the DAO**: filtering raw
mixed-datum coordinates in SQL could exclude valid candidates before transformation. That is a
correctness-over-speed decision and the right one; its cost is now quantified rather than unknown.

**Evidence.** `DatabaseScaleBenchmark.kt`, 100 → 50,000 records. 10 k → 50 k is 5× the rows for
8.3× the time; at 50,000 each query is ~1 s (`getNearest` worst at 1143 ms). Indexed paths stay
flat — `getById` and `count` ~1 ms at every size — which confirms the primary-key index works and
isolates the cost to the scans. Full table and curve shapes in `database-performance.md`.

**Robolectric SQLite is not Android SQLite**, so the absolute times do not transfer; the linear
shape, which is what identifies a full scan, does.

**Correction (not applied, deliberately).** Do nothing while jobs are small. If large jobs become
real: page the list query, then consider an indexed normalised-WGS84 shadow column for bounds
queries, which would let SQL filter without the mixed-datum hazard. Measure on-device first.

---

## N-10 — CI's Android job fetches Robolectric's runtime jar over the network with no cache or fallback — **Confirmed, not fixed**

| | |
|---|---|
| Severity | **Medium** (CI reliability; no runtime impact) |
| Component | `.github/workflows/ci.yml`, Robolectric configuration |
| On `main`? | **Yes** — pre-existing |
| User impact | None at runtime. Blocks merges non-deterministically. |
| Surveying accuracy | None |

**Root cause.** Robolectric downloads its `android-all` runtime jar from Maven Central when the
first Robolectric test class initialises. The workflow caches Gradle state but nothing pins or
pre-fetches that artifact, and Robolectric has no offline fallback, so a single transient network
error fails **every** Robolectric test class in the module.

**Evidence.** Run `46360975754` (commit `ff6a90b5`): `2009 tests completed, 62 failed, 1 skipped`.
All 62 failures are `classMethod FAILED` — failure during class initialisation, before any test
body ran — and all 62 share one stack:

```
java.lang.AssertionError at MavenArtifactFetcher.java:129
Caused by: java.util.concurrent.ExecutionException at AbstractFuture.java:168
Caused by: java.io.IOException at HttpURLConnection.java:2028
```

Checked explicitly: 62 of 62 failures carry `MavenArtifactFetcher.java:129`, and no failure has any
other root cause. The `geokit libraries (JVM)` job in the same run **passed** — those tests are pure
JVM and use no Robolectric. The same suite passes locally, where the artifact is already in the
Gradle cache.

**This is not a code defect and not attributable to N-1.** A failure during class initialisation of
62 unrelated test classes, with an identical network stack and a passing pure-JVM job, is an
infrastructure failure.

**Confirmed by re-run.** Run `46361840764` on `9d3d0690` — the same branch, four commits later, with
the N-1 fix unchanged — completed **green on both jobs**: `geokit libraries (JVM)` success,
`Android app` success. Identical code path, different outcome, so the earlier failure was transient
by demonstration rather than by argument. **The fix branch is CI-green.**

**Correction available (not applied).** Add Robolectric's `android-all` jars to the Actions cache,
or set `robolectric.offline=true` with a vendored dependency, or configure
`robolectric.dependency.repo.url` to an internal mirror. Not applied here: it changes CI
configuration, which is outside the benchmark's scope and was frozen for the night.

**Relationship to D-13.** The branch audit recorded D-13 — CI never ran on this feature branch.
That is now confirmed from the workflow file rather than inferred: the triggers are

```yaml
on:
  push:
    branches: [ main ]
  pull_request:
  workflow_dispatch:
```

A push to any branch other than `main` runs nothing, and the branch had no pull request, so no run
was ever created. Both CI runs seen tonight were manual `workflow_dispatch` invocations.

**Updated 10:13, after PR #36 was opened at 10:11.** The second clause of that premise no longer holds, and
the distinction matters: `pull_request` **is** a trigger, so opening the PR started a CI run
immediately (`pull_request` on `32596cc2`). D-13 is therefore narrower than "CI never runs on
feature branches" — it is **"a push to a feature branch runs nothing"**. An earlier summary line in
`README.md` had compressed it to the broader, false form and has been corrected. Nothing about N-10
changes: that is a Robolectric artifact-download failure, independent of how the run is triggered.

---

## N-11 — The "mesh too large" message quotes a ceiling the device cannot reach — **Confirmed, not fixed**

| | |
|---|---|
| Severity | **Low** (misleading message; no data or accuracy risk) |
| Component | `ui/openinar/ModelGeometryAvailability.kt:10` |
| On `main`? | **Yes** — pre-existing |
| User impact | A user whose model is refused for exact selection is told a limit **1.75× larger** than the real one, so a model well under the stated limit is rejected with no explanation that fits. |
| Surveying accuracy | None — exact selection is unavailable either way; only the explanation is wrong |

**Root cause.** The message is a fixed string:

```
MESH_LIMIT("Exact selection is unavailable: mesh exceeds this device's indexing limit
            (up to 200,000 vertices or 300,000 triangles)")
```

It says *"this device's"* but the figures are the library's compile-time constants
(`MAX_VERTICES` / `MAX_TRIANGLES`). The limit actually applied is derived at runtime from the heap:
`GeometryIndexBudget.buildLimits(available)`, which on this tablet yields **114,457 vertices /
171,685 triangles** — the budget is `maxMemory()/8`, capped at 64 MiB, and this device's
`heapgrowthlimit` is 256 MiB.

| | vertices | triangles |
|---|---:|---:|
| Message claims | 200,000 | 300,000 |
| Actually admitted (256 MiB heap) | **114,457** | **171,685** |
| Heap required to admit the claimed ceiling | — | **432 MiB** |

So the stated maximum is not reachable on any device with less than ~432 MiB of heap, and a model of
(say) 250,000 triangles is refused while the message says 300,000 is allowed.

**Reproduction — demonstrated, not inferred.** The application's own test-anchor asset
(`pin.glb`, 300,000 triangles / 163,492 vertices) was pulled from the tablet and passed to
`GlbMeshReader.read` at each limit set in turn:

| limits used | outcome |
|---|---|
| benchmark harness (4,000,000 / 6,000,000) | ADMITTED — 163,492 verts / 300,000 tris |
| **library declared max (200,000 / 300,000)** | **ADMITTED** |
| **this device, `buildLimits(32 MiB)` (114,457 / 171,685)** | **`IllegalArgumentException: "Mesh extraction budget exceeded"`** |
| eager path (20,000 / 30,000) | `IllegalArgumentException: "Mesh extraction budget exceeded"` |

So a model that the *advertised* ceiling admits is refused by the ceiling actually in force. The
thrown message is matched verbatim by `extractionFailure()`, which maps it to **`MESH_LIMIT`** — the
state whose text quotes the ceiling that just admitted it.

Supporting arithmetic, verified independently in `model-capacity.md`:
`buildEstimate(200_000, 300_000)` = 57,848,576 B = 55.2 MiB against a 32 MiB capacity; the capacity
benchmark admits 171,685 triangles and refuses more.

**No user impact from this asset specifically.** `pin.glb` is a test asset, and
`preflight()`'s first branch returns `TEST_ASSET`, so it never enters the geometry path at all. The
defect is the message any *user* model in that size range would produce.

**Correction (not applied).** Interpolate the figures actually in force — the `buildLimits` result
for the current heap — into the message instead of the constants. This is **not** a one-line change:
every `ModelGeometryAvailability` entry carries a fixed `message` string, so a per-device message
means giving this entry a parameterised form. Deferred for the same reason as N-6: the AR path had
already been changed for N-1 and had a clean regression recorded against it, and restructuring an
enum for a Low-severity wording issue was not worth invalidating that at this point in the window.

**Relationship to N-3.** This is the user-visible face of N-3. N-3 says the cost model is ~2–2.5×
pessimistic; N-11 is the consequence a user actually meets. Re-deriving the budget constant (the
N-3 recommendation) would narrow this gap but **not** close it — the message would still be quoting
constants rather than the limit in force, so both need doing.

---

## N-12 — Native heap grows ~20 MB/hour while the user simply stays in AR — **Confirmed on two builds, unattributed**

| | |
|---|---|
| Severity | **Medium**, pending a plateau test — would be High if growth proves unbounded |
| Component | Unknown — ARCore, Filament, or the app's own AR path; not attributed |
| On `main`? | **Yes — measured on both.** `main` +19.4 ±5.8 MB/h over 29.6 min; fix branch +22.5 ±1.6 MB/h over 34.9 min. Intervals overlap, so **`1b24c48e` does not address it** |
| User impact | ~22 MB native heap per hour of continuous AR use, the normal field workflow |

**Finding.** Reproduced over two independent runs on two builds, hours apart, threads flat in both:

| build | window | native, post-warm-up | native range |
|---|---|---|---|
| fix `1b24c48e` | 34.9 min, n = 70 | **+22.5 ±1.6 MB/h** | 205.8–227.2 MB |
| `main` `e565a5a5` | 29.6 min, n = 59 | **+19.4 ±5.8 MB/h** | 200.4–232.3 MB |

**Quote ~20 MB/h.** On the fix build the slope is monotone across all seven 5-minute buckets and
stable against how much warm-up is discarded (+25.85 ±2.63 raw, +22.51 ±1.55 at 5 min, +21.64 ±1.85
at 10 min), so it is growth, not startup settling.

**Distinct from N-1 and N-2.** Threads are flat (+0.85/h, CI ±1.54 — spans zero), so it is not the
ARCore executor leak, which is quantised per *visit*. N-1 is fixed on this build and was also
per-renderer, not per-unit-time. This is a rate that accrues with time spent in AR, which no
enter/leave benchmark in this directory can observe.

**Evidence.** `ar-soak.md` §2 (fix build: regression, warm-up sensitivity, bucket means) and §5
(`main`, side by side). Raw data `$BENCH_OUT/ar_soak_120_fix1/metrics.csv` **pid 28741 only** and
`$BENCH_OUT/ar_soak_30_fix2/metrics.csv` — whose `fix2` tag is wrong, it ran on `main`; the APK
checksum decides, not the tag. Chart `charts/ar-soak-native.svg` overlays both.

**Not established.** Two runs, but **one per build**, both on a stationary desk watching an
unchanging scene — they replicate the rate, not the conditions. A *moving* tablet accumulating
planes and feature points is the realistic case and is likely worse. No attribution (`heapprofd`
unavailable); **no plateau test** — whether growth levels off once ARCore's caches fill is the
question that decides the severity, and it needs 2–4 uninterrupted hours. Do not extrapolate the
rate to a working day: that would be 20× the measured window.

**Correction.** None yet — attribution must come first. Highest-value next measurement in this
directory.
