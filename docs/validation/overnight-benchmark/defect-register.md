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

**Before/after.** Native growth 25.8 → 11.0 MB (−57 %), PSS 55.4 → 30.2 MB (−46 %) over five
cycles. **Single run, not repeated — provisional.**

**Regression test.** None added; the resource is native and not observable from a JVM unit test.
A `NativeResourceTracker` invariant test (every resource created is released on teardown) would
cover this class of defect and is recommended.

**Remaining uncertainty.** ~11 MB per five cycles still unattributed after the fix.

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
executor down; keep-alive is 0, so workers never exit. After close the pool has zero referrers —
unreachable and unstoppable from app code.

**Evidence.** JDWP/JDI referrer walk; see `thread-retention.md`.

**Correction.** None possible in this application. Remedy is ARCore `Session` reuse across visits
(untested, risks anchoring correctness) plus an upstream report to Google.

---

## N-3 — Geometry budget cost model ~2–2.5× pessimistic — **Confirmed (desktop), action deferred**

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
