# Overnight benchmark

**Start 2026-11-29 23:25 EST. Hard deadline 2026-11-30 08:00 EST.** Window 8.6 h.

Index and resume point. If the session that produced this is gone, read this first: it records what
is settled, what is running, and what to do next, so nothing has to be rediscovered.

## Read in this order

| Document | What it covers |
|---|---|
| [`executive-summary.md`](executive-summary.md) | **Start here.** Findings, answers to the research questions, what was not done |
| [`recommendations.md`](recommendations.md) | What to do next, ordered, including four things explicitly *not* to do |
| [`defect-register.md`](defect-register.md) | N-1…N-11 with severity, evidence and status |
| [`blockers.md`](blockers.md) | B-1 device AR automation: every approach tried and what would unblock it |
| [`manual-validation-required.md`](manual-validation-required.md) | What needs a person, a moving tablet, or hardware not available |
| [`environment.md`](environment.md) | Device, builds, APK hashes, toolchain, measurement caveats |
| [`ar-memory-leak.md`](ar-memory-leak.md) | The leak end to end: causes, the fix, what it recovers |
| [`thread-retention.md`](thread-retention.md) | Thread attribution by JDWP/JDI, with a per-group classification |
| [`geometry-index-performance.md`](geometry-index-performance.md) | Indexing, picking, snapping, concurrency; findings G-1…G-3 |
| [`model-capacity.md`](model-capacity.md) | Exact admission ceiling for this tablet, and the `largeHeap` arithmetic |
| [`file-deletion-safety.md`](file-deletion-safety.md) | Deletion containment checked against the real f2fs filesystem (task R9) |
| [`glb-robustness.md`](glb-robustness.md) | 22 malformed-GLB fixtures and how the reader handles them |
| [`gnss-performance.md`](gnss-performance.md) | Parse/fuse throughput and behaviour on a 93 %-malformed stream |
| [`geokit-performance.md`](geokit-performance.md) | UTM and geodesic throughput with accuracy assertions |
| [`database-performance.md`](database-performance.md) | Query latency from 100 to 50,000 records |
| [`ar-soak.md`](ar-soak.md) | **Growth inside one AR session (N-12)**, and why the 2 h soak yielded 35 min |
| [`continuous-soak.md`](continuous-soak.md) | Long non-AR soak with the receiver live |
| [`execution-manifest.md`](execution-manifest.md) | Generated task statuses, and the **07:29 teardown check** (build, user data, assets removed) |

Harnesses live in `scripts/bench/`; benchmark tests are gated on environment variables so ordinary
runs and CI skip them (verified: each reports `tests="1" skipped="1"` when unset).

## Charts

Rendered by `scripts/bench/charts.py` from the raw CSVs, as dependency-free SVG so they live in the
repository as text while the CSVs stay outside it.

| Chart | Shows |
|---|---|
| [`picking-latency.svg`](charts/picking-latency.svg) | ray-pick median and p99 flat across five orders of magnitude of triangle count (**synthetic** models; the real asset is 3–6× slower — G-4) |
| [`geometry-build-time.svg`](charts/geometry-build-time.svg) | BVH construction time, near-linear to 1M triangles |
| [`geometry-retained-memory.svg`](charts/geometry-retained-memory.svg) | retained index memory vs triangle count (finding G-1) |
| [`database-latency.svg`](charts/database-latency.svg) | list and nearest queries turning linear (finding N-9) |
| [`gnss-throughput.svg`](charts/gnss-throughput.svg) | NMEA throughput against a receiver producing ~45/s |
| [`soak-memory.svg`](charts/soak-memory.svg), [`soak-threads.svg`](charts/soak-threads.svg) | the non-AR soak, 84 samples over 43 min — **15 samples contaminated by my own AR testing are excluded**, as in `soakstat.py`; the x-axis is real elapsed minutes |
| [`ar-soak-native.svg`](charts/ar-soak-native.svg) | native heap climbing ~20 MB/h through continuous AR on **both builds** (N-12); each run is cut at its first pid change, so the restarted process after 04:03 is excluded |
| [`soak-part1-memory.svg`](charts/soak-part1-memory.svg) | soak segment 1 |

## Ground truth already established (do not re-derive)

| Fact | Value | How |
|---|---|---|
| Device | Samsung SM-X940, Android 17 / SDK 37, arm64-v8a, 8 cores, 11.2 GiB RAM | `getprop`, `/proc/meminfo` |
| Java heap cap | **256 MiB** (`heapgrowthlimit`), no `largeHeap` in the manifest | verified |
| Geometry budget | **32 MiB** = heap/8, capped 64 MiB → admits ~114 k verts / 171 k tris empty | computed from shipped constants |
| Receiver | Emlid Reach RS2+, RTK Fix, ~45 NMEA/s, streaming throughout | live |
| Existing user data | 6 coordinates, 2 models (12-triangle test cube ×2) — **must survive** | inventoried |
| Also on device | `files/debug_models/pin.glb`, **300,000 tris / 163,492 verts**, extracted from the APK by `TestAnchorController`; excluded from geometry indexing by `preflight` as a test asset | inspected |
| CI on feature branches | **a push runs nothing** (`on: push` is `branches: [ main ]` only); a **pull request does** run it, as does `workflow_dispatch` | workflow file (D-13, N-10) |
| Schema | 15 on every build under test; no migration risk when swapping APKs | diffed |

## The AR leak — settled findings

Leaving the AR screen retains resources permanently (no decay over 2 min idle).

**Threads — attributed, measured.** ARCore's Geospatial gRPC client
(`com.google.geo.ar.lib.ArcoreGrpcClient.t2Channel`, channel to `arcore.googleapis.com`) is handed a
`newFixedThreadPool(4)`. `Session.close()` tears down the channel but never calls `shutdown()` on
that executor; keep-alive is 0 so the workers never exit, and after close the pool has **zero
referrers** — it is unreachable and unstoppable from app code. Exactly one new pool per AR visit.
Attributed over JDWP/JDI by walking referrers (the app build is debuggable); the root-only ANR trace
was not needed. **No application-level fix exists for this.** Remedy would be ARCore `Session` reuse
across visits. **Now reported upstream:** [google-ar/arcore-android-sdk#1808](https://github.com/google-ar/arcore-android-sdk/issues/1808)
(2026-11-30, open, no maintainer response yet).

**Memory — partly fixed.** `AssetLoader` does not own the `MaterialProvider` handed to its
constructor (`AssetLoader.destroy()` calls only `nDestroyAssetLoader`; verified against the gltfio
1.81.0 AAR, where `UbershaderProvider` exposes `destroy()`, `destroyMaterials()` and
`getNativeObject()`). The app built it inline and never destroyed it, leaking its materials and
native object once per renderer. Fixed on `fix/filament-material-provider-leak` (`1b24c48e`). **Full regression clean (2374 tests,
0 failures, 4 skipped) and CI green on both jobs** (run `46361840764`).

**Confirmed over three repetitions per arm**, five AR cycles each, arms alternating
(`scripts/bench/abstat.py`):

| metric | `base` = `main` `e565a5a5` | **`fix`** `1b24c48e` | ranges overlap? |
|---|---|---|---|
| **native heap growth / 5 cycles** | 27.3 MB *(23.9–29.5)* | **4.3 MB** *(2.4–5.4)* | **no** |
| total PSS growth / 5 cycles | 19.6 MB *(−4.2–39.8)* | −7.9 MB *(−14.0–9.0)* | yes |
| thread growth / 5 cycles | 22 *(21–24)* | 22 *(20–24)* | yes |

**Native heap −84 %** (a factor of 6.3), ranges never within 18 MB of each other, reproduced in all
three pairs. **Threads unchanged** (p = 1.000) exactly as predicted for a Filament-side fix.

Three cautions, all recorded in `ar-memory-leak.md`:
1. **The earlier "PSS −46 %" is withdrawn.** PSS varies ~44 MB *within* the base arm; it cannot
   resolve this effect on this device. Quote native heap, not PSS.
2. **Significance is not claimed.** At n = 3 per arm the smallest attainable two-sided Mann-Whitney
   p is 0.100 and the native result sits exactly on that floor. The evidence is non-overlap and
   consistency, not a p-value.
3. **This compares `main` to the branch tip**, so it spans the whole branch, not the provider commit
   alone. Isolating that commit's share still rests on a single run (25.8 → 11.0 MB native).

**Dismissed:** fast re-entry (3 s vs 10 s gap) does not worsen the leak — +5 threads/cycle either
way. `startVpsCheck()` does discard its future and the callback captures the fragment
(`OpenInARFragment.kt:510`), but the leaked executors have no referrers after close, so it is not the
cause; worth fixing as hygiene only. The 8-thread `pool-18` group is once-per-process, not
per-session. Pool numbering advancing ~6/session is partly the app's socket.io scheduler churning,
which is not a leak.

**A separate problem, found last (N-12).** Enter/leave cycling is not the only way this
application grows. Across two runs of continuous AR — 34.9 min on the fix build and 29.6 min on
`main` — native heap climbs **~20 MB/h** with **threads flat** in both (+22.5 ±1.6 and +19.4 ±5.8
MB/h; threads +0.85 ±1.54 and −0.73 ±1.99). So it is neither N-2 (per visit, thread-shaped) nor N-1
(per renderer, fixed on one of these builds and absent from the other) — it is a *rate* that accrues
with time in AR, which no enter/leave benchmark can see, and **`1b24c48e` does not address it**.
Unattributed, both runs on a stationary desk, and **no plateau test**: see `ar-soak.md`. Do not
extrapolate it to a working day.

**Open:** after the fix, **~4.3 MB of native growth per five cycles** (~0.9 MB/visit) is still
unattributed — smaller than the ~11 MB an earlier single run suggested. Needs `heapprofd`, which
was unavailable. The per-visit *PSS* retention figure is withdrawn as unmeasurable, not merely
unattributed.

## Tooling

- `scripts/device-memory-bench.sh` — single labelled snapshot, shell. Validated: EGL+GL mtrack sums
  exactly to the App Summary Graphics figure.
- `scripts/bench/overnight.py` — **resumable runner**. `--list`, `--run <ids>`, `--repeat <tag>`,
  `--deadline HH:MM`. Writes `manifest.json` after every task; a task that does not finish is
  recorded `FAILED` / `TIME_LIMIT_REACHED` / `SKIPPED`, never `COMPLETED`. Re-running skips tasks
  already completed. Raw output goes to `$BENCH_OUT` (scratch, outside the repo).

Set `BENCH_OUT` to a scratch directory before running. Device taps assume landscape 2960×1848 and
the navigation drawer; `uiautomator dump` does **not** work on this app (the 45 Hz GNSS stream keeps
the UI from ever going idle), so tap targets are fixed coordinates confirmed by observed effect.

## Order of work (priority from the brief)

1. **P1 leak** — root cause found and fixed; the confirming A/B repeat **completed, 3 reps/arm**
   (B-1 resolved 01:20, matrix finished 03:19).
2. **P2 large models / geometry** — needs a synthetic GLB generator; the tablet has only a
   12-triangle cube in the user's model library, so nothing realistic had ever been measured through
   the normal model path.
3. **P3 soak** — non-AR soak done twice (~124 usable min, `continuous-soak.md`); **AR soak
   partially done** — 34.9 of 120 min, ended by an unexplained package replacement, and it produced
   N-12, since confirmed on `main` by a second 29.6 min run (`ar-soak.md`); **navigation soak
   FAILED** — Play Protect's dialog held the foreground.
4. **P4/P5** — largeHeap comparison, GeoKit/db/GNSS baselines.

## Rules in force

Preserve all user data. No `main` merges. No app-data clear, no factory reset. Disposable benchmark
assets must be labelled and removed at the end. Restore the tablet to a validated build before
08:00. Never report an unexecuted benchmark as completed.

**All of these held, and were checked rather than assumed** — see `execution-manifest.md`
§ Teardown for the 07:29 verification: device on `main` `e565a5a5`, **6 coordinates / 2 models /
schema 15 intact**, benchmark APKs removed from `/data/local/tmp`, nothing of the tablet's own
touched, `main` never merged into. The one gap: the tablet's *pre-session* build was never recorded,
so "restored to a validated build" means it is on the CI-green merge base, not that it was returned
to a measured starting state.
