# Device memory and performance benchmark — SurReal AR

Measurements taken on the connected physical tablet. Every number here was produced by a command
run against the device; nothing is estimated, and scenarios that were **not** executed are listed as
such in §9 rather than left to look like results.

## 1. Device

| | |
|---|---|
| Model | Samsung **SM-X940** (`gts12uwifi`, Galaxy Tab S10 Ultra class), `ro.build.characteristics=tablet` |
| OS | Android **17**, SDK **37**, build `CP2A.260605.016.X940XXU1AZH3` |
| CPU | arm64-v8a, 8 cores (CPU part `0xd8b`) |
| RAM | 11 739 588 kB total (≈11.2 GiB); 12 582 908 kB swap (zram) |
| Display | 1848 × 2960, density 280 dpi (used in landscape, 2960 × 1848) |
| Storage | `/data` 223 G, 201 G available (10 % used) |
| **App heap limit** | `dalvik.vm.heapgrowthlimit=256m`, `heapsize=512m`, `heapstartsize=8m` |
| **largeHeap** | **not set** in `AndroidManifest.xml` → `Runtime.maxMemory()` ≈ **256 MiB** |
| Thermal at start | Status 0 (none), AP 36.5 °C, SKIN 25.9 °C |
| Power | On battery, 77 % (not charging) |
| GNSS | **Emlid Reach RS2+ connected and streaming**: RTK Float, 24–27/27 sats, HDOP 0.7, base 1116, ~45 NMEA sentences/s |

The live receiver matters: every measurement below includes a real 45 Hz NMEA pipeline running in
the background, so these are not quiet-app numbers.

## 2. Builds compared

| Build | Commit | APK | Notes |
|---|---|---|---|
| Baseline | `4f54f60c` (`main`) | 72 318 847 B | built in a separate git worktree |
| Feature | `2c3b4586` (`feature/ar-model-stabilization-final`) | 73 730 466 B | `assembleDebug` reported **UP-TO-DATE** against the committed sources, so the APK provably matches the tree |

Both are `debug`, signed with the committed shared debug keystore, so `adb install -r` replaces in
place. **No application data was cleared at any point**: `firstInstallTime` stayed
`2026-11-19 11:17:56` across all four installs, and the three `surveying_app.db*` files were present
after each. Both builds are Room schema **15** — the diff between them touches no schema, entity or
migration file (only `AppDatabaseRoomTest.kt`), so switching builds in either direction cannot
trigger a migration or a destructive downgrade.

The device was left on the **feature build** at the end.

## 3. Method

`scripts/device-memory-bench.sh` (committed) captures a labelled snapshot into raw files plus one
parsed CSV row: `dumpsys meminfo`, `dumpsys gfxinfo … framestats`, `/proc/<pid>/status`, thermal and
battery. Parsed columns include total PSS/RSS/swap, the App Summary split (Java, native, code,
stack, graphics), `EGL mtrack` / `GL mtrack`, native and Dalvik heap *alloc*, thread count, bitmap
allocations, and the Objects counts (Views, ViewRootImpl, Activities, AppContexts, binders).

Parsing was validated against the raw dump: `EGL mtrack` (21 915 kB) + `GL mtrack` (18 564 kB) =
40 479 kB = the App Summary `Graphics` figure, so the columns agree with the device's own totals. A
value the build does not report is written **empty**, never zero — `Gfx dev` is not reported on this
device and is blank throughout.

Raw captures live outside the repository (session scratch directory) and are deliberately not
committed; the CSVs they were reduced from are summarised here in full.

UI navigation used `adb shell input tap` against the navigation drawer. `uiautomator dump` is
unusable on this app — it fails with "could not get idle state" because the 45 Hz NMEA stream keeps
the UI permanently animating — so tap targets were taken from screenshots and confirmed by observed
effect.

**Idle variance:** repeated snapshots of an untouched foreground app varied by ~25 MB PSS and the
Java heap swung between 35 and 59 MB. Single samples are therefore not meaningful; every conclusion
below rests on a trend across repeats.

## 4. Startup and steady state

| Measurement | main `4f54f60c` | branch `2c3b4586` |
|---|---|---|
| Cold start `TotalTime` | 1239, 1208, 1263 ms (**mean 1237**) | 1251, 1205, 1255, 1242, 1203 ms (**mean 1231**) |
| PSS settled after cold start | 302 MB | 303, 299, 286, 299, 299 MB (**mean 297**) |
| Threads at rest | 91 | 87–90 |

**No startup or baseline-memory regression.** The 6 ms difference in mean cold start is far inside
the 50 ms spread of individual runs.

Idle for two minutes after a cold start: PSS 306 → 336 MB, native heap 65 → 93 MB. This is drift in
a process receiving 45 NMEA sentences/s, not a monotonic climb — see §6, where a longer hold is flat.

### Background / foreground, five cycles (branch)

| cycle | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|
| backgrounded PSS (MB) | 242 | 234 | 229 | 237 | 239 |
| foregrounded PSS (MB) | 296 | 291 | 290 | 293 | 296 |
| backgrounded graphics (MB) | 36 | 35 | 35 | 36 | 36 |
| foregrounded graphics (MB) | 92 | 92 | 93 | 92 | 93 |

Flat across all five cycles, with graphics correctly released on background (≈93 → ≈36 MB) and
restored on return. **No leak on the background/foreground path.**

## 5. AR: entering and leaving — a real, pre-existing leak

This is the significant finding.

### Peak while AR is open

PSS ≈ 740 MB, graphics ≈ 340 MB, native ≈ 230 MB, ~200 threads — on both builds. Entering AR costs
roughly **+330 MB PSS, +170 MB graphics and +90 threads** over the non-AR app.

### Retained after leaving AR, five identical enter/leave cycles

| AR-closed cycle | main PSS | branch PSS | main threads | branch threads | main native | branch native |
|---|---|---|---|---|---|---|
| 1 | 381 MB | 382 MB | 128 | 127 | 108 MB | 116 MB |
| 2 | 396 MB | 402 MB | 136 | 134 | 115 MB | 123 MB |
| 3 | 425 MB | 419 MB | 142 | 140 | 126 MB | 131 MB |
| 4 | 413 MB | 431 MB | 146 | 145 | 131 MB | 135 MB |
| 5 | 454 MB | 438 MB | 154 | 150 | 141 MB | 142 MB |
| **growth over 5 cycles** | **+74.9 MB** | **+56.8 MB** | **+26** | **+23** | **+33.4 MB** | **+26.4 MB** |

**The leak is pre-existing on `main` and is not a regression introduced by this branch.** On every
axis the branch is equal to or slightly better than the baseline, within noise.

### It is retention, not deferred release

After leaving AR and holding idle, nothing comes back:

| | t+0 s | t+30 s | t+60 s | t+90 s | t+120 s |
|---|---|---|---|---|---|
| threads | 123 | 122 | 122 | 122 | 122 |
| PSS (kB) | 441 377 | 447 954 | 449 363 | 452 427 | 451 499 |
| native (kB) | 117 832 | 121 388 | 124 164 | 123 408 | 123 972 |

Baseline for that process before any AR was **90 threads**. Two minutes after the AR screen closed
it sits at 122 and PSS does not decline at all. So this is neither delayed GC nor slow asynchronous
cleanup.

### What exactly is retained

Thread-name diff across one clean open/close from a freshly started process (90 → 178 → 127 threads):

*Released correctly* — `JobSystem::loop` ×6 (Filament), `tango_pool_hp` ×4 and `tango_pool_lp` ×6
(ARCore), `grpc-okhttp`, most `drishti/` (MediaPipe).

*Retained* — `pool-15-thread-*` ×8 and `pool-14-thread-*` ×4 (Java `Executors` pools),
`DefaultDispatcher` ×11, `MTC_vio` ×5, plus one each of `CameraManagerGlobal`, `CameraDeviceExecutor`,
`MetadataUnit`, `drishti/`, `GoogleApiHandler`, `ar-track-log`.

Across the five-cycle run the surviving pools were numbered **15, 21, 27, 33, 39, 45** — the counter
advancing by exactly 6 per AR session, with ~4 threads of one pool surviving each time. That is the
per-cycle component. `pool-N-thread-M` is `Executors.defaultThreadFactory()` naming; the app's own
executors all use named factories (`ar-track-log`, `nmea-diagnostics`, …), so these pools are
created inside the library stack, not by application code.

### The application's own teardown is correct

Checked, and each verified rather than assumed:

- `onDestroyView` runs on every cycle — the log shows an "AR screen closed" line paired with every
  "AR screen opened".
- Filament is destroyed and its `JobSystem` threads do go away.
- ARCore's own `tango_pool_*` threads do go away.
- `DisplayManager.registerDisplayListener` / `unregisterDisplayListener` are symmetric
  (`onResume` / `onPause`), and both handlers are cleared with `removeCallbacksAndMessages(null)`.
- `session.close()` is launched on `appScope`, which is an **application**-scoped
  `CoroutineScope(SupervisorJob() + Dispatchers.Default)` created in `SurRealApplication` and never
  cancelled — so the close is not being cancelled with the view. No "AR session close failed" line
  appears in the log.

**Conclusion on cause.** The retention is below the application layer, in the ARCore / Play Services
/ camera-HAL stack, and is driven by repeatedly constructing and closing an ARCore `Session` — one
per AR screen visit. The documented remedy is to hold a single `Session` for the host Activity and
`pause()`/`resume()` it across visits instead of `close()`ing and recreating. That is an AR
session-lifecycle change, and the thing most likely to break is anchoring and tracking correctness,
which **cannot be validated on a stationary desk**. It is therefore written up here rather than
applied as part of this branch — see §10.

### Control: is it AR-specific?

Opening and closing the **Map** screen four times grew threads 88 → 95 (≈+1.75/cycle) with PSS
roughly flat (311 → 325 MB, fluctuating). So the Maps SDK retains a little, but AR is the dominant
source at roughly three times the thread rate plus ~12 MB per cycle.

### Practical significance

Honest framing: on *this* tablet the leak is real and measurable but unlikely to be fatal. The
**Java** heap is not what grows — it oscillates 45–100 MB against a 256 MiB limit, so there is no
`OutOfMemoryError` path. The growth is native and graphics memory on a device with 11.2 GiB of RAM
and 12 GB of zram. Twenty AR entries in a field session would imply roughly +240 MB and +100
threads, reaching perhaps 700–800 MB PSS — large, but survivable here. On a 4 GB device the same
pattern would be a much more serious problem.

## 6. Sustained AR operation

Continuous AR for 8 minutes 20 seconds on the branch build, with the receiver streaming throughout:

| | t+0 | t+100 s | t+200 s | t+300 s | t+400 s | t+500 s |
|---|---|---|---|---|---|---|
| PSS (MB) | 798 | 760 | 734 | 743 | 738 | 736 |
| native (MB) | 275 | 266 | 260 | 263 | 262 | 261 |
| graphics (MB) | 302 | 305 | 305 | 305 | 305 | 305 |
| threads | 211 | 203 | 205 | 203 | 204 | 204 |

**A single long AR session is stable.** Memory settles ~60 MB *below* the entry spike and then holds
flat; graphics is constant to within 3 MB; thread count is steady. Thermal status remained **0** with
AP at 36.5 °C — no throttling over the run.

This is the important counterpart to §5: the problem is not running AR, it is *re-entering* it. A
surveyor who opens AR once and works in it is fine; one who moves repeatedly between AR and the
map accumulates the per-visit cost.

The run was 8 min 20 s rather than the requested 15 min, to fit the harness timeout; the trend is
flat over the last 400 s and the §5 idle-decay test independently covers post-session behaviour.

## 7. Geometry index budget on this device

Computed from the device's actual heap limit and the shipped constants, not assumed:

| | |
|---|---|
| `Runtime.maxMemory()` (no `largeHeap`, growth limit 256m) | 256 MiB |
| `GeometryIndexBudget.capacity()` = heap/8, capped at 64 MiB | **32 MiB** |
| `MAX_VERTICES` / `MAX_TRIANGLES` | 200 000 / 300 000 |
| `buildLimits()` with an empty cache | **114 457 vertices / 171 685 triangles** (fraction 0.572) |
| `buildEstimate` for those | 32.0 MiB — fits exactly, by construction |
| `buildLimits()` with 1 MiB already indexed | 110 765 vertices / 166 147 triangles |

So on this tablet the DF-2 fix admits an index for a model of roughly **114 k vertices / 171 k
triangles** without evicting anything, and degrades gracefully as other models occupy the budget.
That is a useful ceiling for real survey models, and it confirms the 64 MiB cap in `capacity()` is
not the binding constraint here — the 256 MiB heap growth limit is.

Two observations worth recording:

- The geometry budget governs only the JVM-side pick index. It is **32 MiB against an AR screen that
  actually consumes ~740 MB PSS**, of which ~340 MB is graphics. The budget is not, and does not
  claim to be, a bound on AR memory as a whole — `docs/ar-precision-placement.md` says so explicitly.
- Enabling `largeHeap` would double `maxMemory()` to 512 MiB and push `capacity()` to its 64 MiB cap.
  That is a product decision, not an audit finding, and is noted only because the budget is derived
  from the heap limit.

## 8. Object counts

No growth in retained UI objects was observed at any point: `Activities` stayed at 1, `ViewRootImpl`
at 1, `AppContexts` at 27, `Views` around 204 on the home screen. Bitmap allocations were ~609 kB.
So there is no Activity/Fragment/View retention — consistent with §5, where what leaks is threads and
native/graphics memory rather than Java objects.

## 9. Not measured, and why

Listed explicitly so none of it is mistaken for a passing result.

**Blocked by available assets.** The device holds only two copies of a 122 kB,
12-triangle test cube (`surreal-test-cube-1m.glb`). Scenarios 6, 7, 8, 11, 12, 16 and 17 —
medium model, large model, multiple models, preview generation, load/unload churn, cache eviction and
model removal — have nothing to exercise. A 12-triangle mesh also cannot meaningfully test the BVH
precomputation or the geometry budget: both are sized for six-figure triangle counts.
Generating and importing synthetic models was **not** done, because the model import workflow is
off-limits without scoped approval and this tablet holds real field data.

**Blocked by needing physical interaction.** Scenarios 9, 10, 14 and 19 — selecting/deselecting
models, translating and rotating them, switching views under load, and sustained model interaction —
need a held, moved tablet with ARCore tracking against a textured scene. The device was stationary on
a desk; ARCore initialised and the camera ran, but no tracked placement or gesture interaction took
place.

**Not attempted.** Perfetto, `heapprofd` and Android Studio's Memory Profiler were not used; the ANR
trace that would have named the leaking pool's creator is root-only on this device
(`/data/anr/trace_00`: permission denied), so the leak is attributed by thread-name diff and
elimination rather than by a Java stack. `dumpsys procstats` and frame-level `gfxinfo` statistics
were captured into the raw files but are not analysed here — with no sustained interactive workload
they would describe an idle view.

**Not applicable.** GPU memory beyond `EGL mtrack` / `GL mtrack` is not visible to standard Android
reporting, as the brief notes; `Gfx dev` is not reported at all on this build.

## 10. Findings

| # | Finding | Severity | Status |
|---|---|---|---|
| B-1 | AR screen teardown retains ~5 threads and ~12 MB PSS per enter/leave cycle, permanently | High | **Pre-existing on `main`. Documented, not fixed — decided 2026-11-30** |
| B-2 | Map screen retains ~1.75 threads per open/close cycle | Low | Pre-existing; Maps SDK |
| B-3 | No startup, steady-state, background or sustained-AR regression from this branch | — | Verified |

### B-1: why it is documented rather than fixed

Fixing it was authorised, and the investigation was carried through to the point of naming the
cause. The outcome is that this is **not** the small application-level defect it first appeared to
be:

- The app's AR teardown is correct on every point that could be checked (listed above): Filament's
  `JobSystem` and ARCore's `tango_pool_*` threads are released, listener registration is symmetric,
  `onDestroyView` runs every cycle, and `session.close()` executes on an application-scoped
  coroutine that is never cancelled.
- The surviving threads are library-created `Executors` pools tied to constructing an ARCore
  `Session` once per AR screen visit. No application code creates them.
- The remedy is therefore to hold one `Session` for the host Activity and `pause()`/`resume()` it
  across visits, rather than `close()`ing and recreating. That is a change to AR session lifecycle,
  and the behaviour most at risk from it is anchoring and tracking correctness.

**Decision (2026-11-30): document, do not fix.** Anchoring and tracking cannot be validated on a
stationary desk — the tablet never tracked a scene during this work — and no automated test in this
repository covers that behaviour. Applying an unvalidated lifecycle change to placement-critical
code, on a branch that is otherwise green and merge-recommended, would trade a measurable but
survivable leak for an unquantified risk to survey placement. The leak is pre-existing on `main`,
so it is not a regression this branch introduces and does not block merging it.

If it is picked up later, the reproduction is in §5: five AR enter/leave cycles with
`scripts/device-memory-bench.sh snapshot` between each, watching `threads` and `native_heap_pss_kb`.
A fix should hold those flat across cycles **and** be validated in the field for anchor placement,
not by memory counters alone.

## 11. Assessment for extended surveying sessions

**Suitable, with one caveat about usage pattern.**

A long continuous AR session is well behaved: memory settles below its entry peak and stays flat for
the duration measured, graphics allocation is constant, thread count is steady, and the device did
not throttle (thermal status 0, AP 36.5 °C) while simultaneously processing a 45 Hz RTK stream. Cold
start is consistently ~1.23 s. Backgrounding releases graphics memory properly and returns cleanly.

The caveat is repeated AR entry. Each visit to the AR screen leaves ~12 MB and ~5 threads behind
permanently, so a session that toggles between map and AR many times will climb steadily. On this
tablet — 11.2 GiB RAM, and with the Java heap itself not growing — that is a slow burn rather than a
hazard, and a surveyor would have to re-enter AR dozens of times in one session before it became
noticeable. On a smaller device it would matter much sooner.

Nothing here was measured with models of realistic complexity, and no AR placement or interaction was
exercised, so this assessment covers process memory and lifecycle behaviour only — not AR accuracy,
rendering quality, or performance under real model load.
