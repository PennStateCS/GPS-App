# AR memory stabilization

Focused audit of the AR Filament/ARCore/model pipeline for the sustained in-AR native memory growth
seen in the overnight device benchmarks (`docs/validation/overnight-benchmark/`, raw data in the
benchmark checkout `benchmarks/overnight-2026-11-30/`). Scope: investigate the implementation, fix
demonstrable defects, and build the diagnostic + benchmark infrastructure to attribute the growth on
the next device run. **The extended device soaks were not run here, and nothing below claims the
growth is resolved** — that needs on-device measurement with the new instrumentation.

Branch: `feature/ar-memory-stabilization` (no merge; PR for review).

## 1. What the prior benchmarks actually show

Read directly from the overnight CSVs, not only the summaries:

- **Single AR session (the `ar_soak_240` run, 168 usable min).** Native heap settled after warm-up
  (~215 MB at 10 min), rose to ~261 MB by 143 min, then **dropped to ~192 MB at 153 min** and stayed
  there. First-half slope ≈ +20.7 MB/h; whole-run slope ≈ +1.2 MB/h (not significant). The large
  mid-run release is the important feature: the native heap did **not** grow without bound — ~70 MB
  came back at once, the signature of a GC/native-trim reclaiming retained-but-freeable allocations.
- **Graphics was flat** at ~301 MB for the entire run. The total-PSS rise over the run (~+31 MB/h
  headline) is driven by **`swap_pss`** (0 → ~106 MB of zram) under host memory pressure, while
  physical **RSS fell** (928 → 840 MB). So the PSS rise is system reclaim, not a graphics or malloc
  leak. (This refines the earlier "graphics bucket drove PSS" phrasing — in these CSVs graphics is
  flat and swap is the mover.)
- **Non-AR is quiet**: ~1.7–2.6 MB/h native across ~124 usable minutes, PSS flat (`continuous-soak.md`).
  Whatever grows, grows in AR — a factor of ~8–12 over non-AR.
- **Enter/leave cycles (`ar_cycles_10`)**: the native floor at the *leave* point climbs
  124 → 142 MB over 10 cycles (~+1.8 MB/cycle), and threads climb 133 → 185 (~+5.2/cycle). The thread
  accrual is the known ARCore Geospatial gRPC executor leak (**N-2**, filed upstream as
  google-ar/arcore-android-sdk#1808, not fixable in-app). ~5 leaked threads × ~350 KB of stack/TLS/
  channel state ≈ ~1.8 MB — i.e. the per-cycle native residue is most simply explained as the native
  cost of the leaked ARCore threads, not a separate Filament/model leak.

The material-provider leak (one `UbershaderProvider` per visit) was already found and fixed
(PR #36 / `1b24c48e`, −84 % per-cycle native); this effort does not touch it.

## 2. Native-ownership audit of the AR pipeline

Audited `ui/openinar/` (renderer, occluder, model/point/plane renderers, fragment lifecycle), the
depth path, lighting, geometry indexing, and the geokit-ar / geokit-models boundaries. The pipeline
is, with the exceptions noted, correct and already well defended:

- **`ArFilamentRenderer.destroy()`** is thorough and ordered correctly: cancels loads, destroys every
  gltfio asset, the resource loaders and asset loader, the caller-owned material provider (materials
  then native object), detaches `UiHelper`, destroys the swap chain, renderer, view, camera, scenes,
  then the engine (deferred 50 ms). Partial init is covered by `NativeResourceTracker`; `destroy()` is
  idempotent. **No defect.**
- **`asset.releaseSourceData()`** is called after `asyncBeginLoad` — the glTF source buffer is freed.
- **IBL** (`applyLighting`): a new `IndirectLight` is built at most ~twice a second on a real light
  change, and the previous one is destroyed. Bounded.
- **Depth image** (`DepthOcclusionSampler`): acquired with `image.use { }` (auto-closed). **Correct.**
- **Point cloud** (`PointCloudRenderer`): `pointCloud.release()` in `finally`; the GL buffer grows-only
  and is reused. **Correct.**
- Anchors are detached, the ARCore `Session` is created once and closed on a never-cancelled app scope,
  object counts (Activities/ViewRootImpl/AppContexts) are flat across cycles (prior audit).

No unbounded in-app leak was found that the prior exhaustive audit had missed. What the audit did find
is **per-frame allocation churn** that is reclaimed only on GC — consistent with the observed
rise-then-release native curve — plus two hygiene items. These are below.

## 3. Suspected growth sources, ranked

Ranked by how well each fits the evidence (single-session growth that plateaus/releases; grows only in
AR; graphics flat; native reclaimed in a step).

1. **ARCore-internal native (depth / Geospatial / camera HAL), reclaimed under memory pressure.**
   *Highest.* Grows only in AR, invisible to `dumpsys` object counts, and the ~70 MB step-release in
   the soak matches an allocator/HAL trim. Not in-app-fixable; the Geospatial thread half of it is
   N-2 (filed upstream). The new instrumentation isolates this by exclusion: if native grows with the
   in-app churn sources (below) held flat, the remainder is ARCore-internal.

2. **Depth-occluder direct-buffer churn (in-app, bounded, reclaimed on GC).** *High, but conditional.*
   `FilamentDepthOccluder.update()` allocates fresh `allocateDirect` position+index buffers on every
   new depth mesh (deliberately — Filament reads them asynchronously, so a buffer must not be reused
   while an upload is pending), and `DepthOcclusionSampler.update()` allocates fresh ~36 KB + ~35 KB
   Java arrays per new depth image. Direct-buffer native memory is freed only when the `DirectByteBuffer`
   is GC'd and its `Cleaner` runs — exactly the accumulate-then-release pattern seen. **Conditional:**
   occlusion is **off by default** (`arOcclusionEnabled`), so whether it drove the recorded soak
   depends on the persisted setting. The new `rs_occ_bytes` / `rs_depth_*` counters make this decisive
   tonight (see §6, comparison A). *Not changed here*: the per-upload allocation is a documented async-
   safety choice, not a defect; a bounded ring of pre-sized buffers is the right follow-up but changes
   depth-upload timing and must be validated on-device, not guessed.

3. **Per-frame Java-heap churn (snapshot + lists), reclaimed on GC.** *Medium; explains the Java
   sawtooth, not native.* Each tracking GL frame allocates a new `ArRenderSnapshot` with two
   `FloatArray(16)` copies plus pose/label/arrow lists (~60 Hz). This is the Java-heap sawtooth
   (32→73 MB) in the data, GC-reclaimed. Left as-is: it underpins the atomic camera/pose snapshot that
   fixes a real rendering race; reworking it risks that invariant for no native benefit.

4. **IBL rebuild churn.** *Low.* ≤2/s, old destroyed each time; a small reclaimable residue at most.
   Now counted (`rs_ibl`) so it can be ruled in or out rather than assumed.

5. **Per-cycle leave-point residue (~1.8 MB/cycle).** *Attributed, not a new leak.* Tracks the N-2
   thread accrual (~5 threads/cycle × stack/TLS/channel). Distinct from the single-session question.

## 4. Confirmed fixes made here

Low-risk hygiene only — no change to GNSS math, NMEA, rendering correctness, placement, DB, or capture.

- **N-6 — VPS availability check leaks the fragment.** `startVpsCheck()` discarded the
  `checkVpsAvailabilityAsync` future, whose callback captures the fragment, so a check resolving after
  teardown kept the fragment reachable. Now the future is held and cancelled in `onDestroyView()`
  (the existing `pendingTerrainAnchors` pattern). `OpenInARFragment.kt`.
- **N-7 — ARCore session close was unobservable.** Nothing recorded when the async `Session.close()`
  finished, so overlap between a close and the next session's construction could neither be shown nor
  excluded. Close start and completion are now logged with the `ar=` id and elapsed time, and counted
  (`arSessionCloseStarted` / `arSessionCloseCompleted`). `OpenInARFragment.kt`.

## 5. New diagnostic capability

`util/ArResourceStats.kt` — a process-wide, thread-safe, allocation-free resource-lifecycle counter
set. It holds **only primitive counters — never a reference to any Filament asset, ARCore session,
buffer or entity**, so it can neither retain nor revive what it monitors. It separates:

- **Cumulative** event counters (since the session reset): Filament assets created/destroyed, model
  preloads started/ok/failed, geometry indexes built, IBL rebuilds, depth meshes built + bytes,
  occluder uploads + bytes, AR sessions created / close-started / close-completed, frames rendered.
- **Retained** gauges (current live count): active Filament assets, live native resources (from the
  renderer's tracker), pending async loads, retained geometry-index bytes, active anchors, occluder in
  scene.

A healthy pipeline shows high cumulative churn and a flat, bounded retained set; a leak shows a
retained gauge climbing with the cumulative counter. `warnings()` flags create/destroy imbalance,
over-release, and (at teardown) an AR session whose close never completed.

Overhead: the only per-frame call is one `AtomicLong` add (`onFrameRendered`). Gauges refresh once per
~second inside the existing tick, not per frame. Wiring:

- Counters incremented at their events in `ArFilamentRenderer`, `FilamentDepthOccluder`,
  `DepthOcclusionSampler`, and `OpenInARFragment` (sessions, anchors).
- Reset at AR-session start (`onCreateView`), so a soak's figures span exactly that session.
- **Export**: the full cumulative-vs-retained snapshot and lifecycle warnings are appended to
  `ar-last-session.txt` (`ArSessionDiagnostics.buildSummaryText`), so every diagnostics export carries
  it.
- **Live**: `OpenInARFragment` logs one compact `AR_RESSTATS …` line a minute (tag `AR`), which the
  benchmark harness captures and folds into each `metrics.csv` row (`rs_*` columns) — so native growth
  can be plotted against its exact source.

## 6. Exact instructions for tonight's benchmarks

Build and record the APK first:

```powershell
.\gradlew.bat :app:assembleDebug
# record: (Get-FileHash app\build\outputs\apk\debug\app-debug.apk -Algorithm SHA256).Hash ; git rev-parse --short HEAD
adb install -r -d app\build\outputs\apk\debug\app-debug.apk    # keeps user data
```

Then run the plan (defines all ten scenarios; the runner skips anything that would overrun the
deadline and records PARTIALLY_COMPLETED rather than a false COMPLETED):

```powershell
$env:BENCH_OUT = "benchmarks\ar-memory-stabilization-<date>\_out"
python scripts\bench\overnight.py --plan scripts\bench\plan-ar-memory-stabilization.txt --deadline 08:00
```

Harness changes this round (`scripts/bench/overnight.py`): recalibrated AR-open tap `(2572,1678)`
(old ones kept as fallback candidates); process-restart, thread-collapse **and foreground-loss**
detection in soaks (a missed Back to the launcher now stops the soak instead of logging non-AR rows);
`thermal`, `batt_c`, `top_pkg`, `mono_s` and the `rs_*` in-app counters added to every row; sample-
cadence gaps detected; a soak `quality` block (throttled samples, max thermal, max battery °C, max
gap, `clean`) recorded in the manifest; and a new `bm_ar_recovery` (scenario 10).

**The two comparisons that settle it (run first):**

- **A — occlusion OFF vs ON.** Run `ar_soak_240` twice, same duration, with the AR depth-occlusion
  toggle off (default) then on (use `--repeat occOFF` / `--repeat occON`). If native grows only with
  occlusion ON and `rs_occ_bytes` climbing, the growth is the in-app depth-buffer churn (bounded;
  ring-buffer follow-up). If native grows with occlusion OFF too, it is ARCore-internal.
- **B — recovery.** `ar_recovery_60`: baseline → 60 min AR → leave → 15 min idle. If the native floor
  returns toward the pre-AR baseline, the in-AR growth was reclaimable (benign). If the post-AR floor
  stays well above baseline, that residue is the real finding.

The ten scenarios (plan file has preconditions): (1) non-AR baseline `idle_20`; (2) empty AR scene,
(3) one small model, (4) one complex model, (5) multiple models — all `ar_soak_60` with the scene set
up by hand and tagged via `--repeat`; (6) repeated load/remove (manual, watch `rs_assets_*`); (7)
repeated enter/exit `ar_cycles_20`; (8) extended static soak `ar_soak_240`; (9) extended interactive
soak `ar_soak_240` with a human driver; (10) post-AR recovery `ar_recovery_60`.

## 7. Expected measurements and the bounded-vs-leak criteria

For each soak, fit native-heap slope over the post-warm-up window and read it **with** the new columns:

| Observation | Reading |
|---|---|
| Native rises then **steps down** ≥ tens of MB at least once; post-AR floor returns near baseline | **Bounded / reclaimable.** Allocation churn, not a leak. Low severity. |
| Native grows and **`rs_occ_bytes` / `rs_depth_*` grow with it**; occlusion-OFF run is flat | In-app **depth-buffer churn**. Bounded; ring-buffer buffer-reuse is the fix, device-validated. |
| Native grows with **occlusion OFF too**, `rs_*` churn counters flat, retained gauges flat | **ARCore-internal.** Not in-app-fixable; the thread half is N-2 (upstream). |
| A **retained** gauge (`rs_active_assets`, `rs_pending_loads`, `rs_indexBytes`) climbs without ceiling | **Genuine in-app leak** — investigate that owner. Not seen in this audit; this is the thing to watch. |
| `rs_assets_created` ≫ `rs_assets_destroyed` with cache not growing | Asset release path missed a case — `warnings()` flags it. |
| `arSessionCloseCompleted` < `arSessionsCreated` at teardown | A session close never returned — strands native state; `warnings()` flags it. |
| Post-AR floor stays well above the pre-AR baseline | The **real residue** — profile with `heapprofd` (unavailable in the benchmark session). |

Decision rule for N-12: **plateau or post-AR recovery ⇒ Low severity, no code change**; **linear
growth that survives leaving AR ⇒ highest-priority defect**, with the new counters naming the owner.

## 8. Automated-test results

Run on Windows PowerShell. Added `app/src/test/.../util/ArResourceStatsTest.kt` (cumulative/retained
split, imbalance and unconfirmed-close warnings, snapshot/compact-line formatting). The existing
`NativeResourceTrackerTest` already enforces the create==release teardown invariant (recommendation 8).

- `:app:compileDebugKotlin :app:compileDebugUnitTestKotlin` — **BUILD SUCCESSFUL** (only pre-existing warnings).
- `:app:testDebugUnitTest` (targeted: `ArResourceStatsTest`, `ArSessionDiagnosticsTest`,
  `NativeResourceTrackerTest`, `DepthOccluderMeshTest`) — **passed**.
- `scripts/bench/overnight.py` — `ast.parse` OK; `--list` shows all tasks including the new ones.
- Full `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug`, `-p libs test`,
  `-p libs checkKotlinAbi` — results recorded in the PR / commit message.

## 9. Remaining uncertainties

- Whether occlusion was on during the recorded soak is unknown; comparison A resolves it.
- The post-fix per-five-cycle native residue (prior ~4.3 MB median) and whether any of it is in-app
  remains open; needs `heapprofd`, not available in the benchmark session.
- N-2 (ARCore Geospatial thread leak) is upstream; session reuse (`pause`/`resume` one Session) is the
  candidate avoidance but changes AR lifecycle and needs field anchoring/tracking validation — out of
  scope here, deliberately not attempted.
- The depth-buffer ring-buffer optimization is identified but **not implemented**: it is correctness-
  adjacent (async upload safety) and must be validated on-device before landing.
