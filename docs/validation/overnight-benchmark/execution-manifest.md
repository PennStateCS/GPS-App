# Execution manifest

Every benchmark attempted, with its status. A task that did not run is recorded as such rather than
omitted. Statuses follow §7 of the brief.

`scripts/bench/summarize.py --manifest` regenerates the machine-recorded portion from
`manifest.json`; this file is the full picture, including work that did not go through the runner.

**One machine record was corrected by hand, and it should be flagged rather than left to be
noticed.** `manifest.json` recorded `ar_soak_120#fix1` as `COMPLETED`, because the runner verified
AR only at launch and could not tell that AR had stopped (see D6). It now reads
`PARTIALLY_COMPLETED` with the reason, `usable_ar_minutes: 34.9` and the build of each segment. The
underlying CSV was **not** touched — every sample it wrote is still there, including the 84.5
minutes that are not an AR soak. Two other entries gained reasons for the same purpose: D7's bare
`app died: process gone` now says why the operator stopped it, and `ar_soak_30#fix2` records that
its arm tag is wrong and that the APK checksum, not the tag, identifies the build.

## Device benchmarks

| # | Benchmark | Status | Notes |
|---|---|---|---|
| D1 | Environment capture (device, heap, thermal, receiver) | `COMPLETED` | `environment.md` |
| D2 | Schema compatibility check across builds | `COMPLETED` | all builds schema 15; data preserved every install |
| D3 | Cold start × 5, three builds | `COMPLETED` | medians 1306 / 1272 / 1347 ms (base/fix/largeheap); pooled sd 35 ms — no build difference |
| D4 | Idle memory, three builds | `COMPLETED_WITH_FINDINGS` | ~25 MB sample-to-sample variance; not a usable discriminator |
| D5 | AR enter/leave A/B, repeats | `COMPLETED_WITH_FINDINGS` | **3 reps/arm**, 01:20–03:19 after B-1 was resolved. Native growth −84 % (27.3 → 4.3 MB/5 cycles), ranges non-overlapping; threads unchanged (p = 1.000); **PSS not measurable** and the earlier −46 % claim withdrawn — `ar-memory-leak.md` |
| D6 | AR continuous soak | `PARTIALLY_COMPLETED` | 120 min requested, **34.9 min of verified AR obtained** (03:28–04:03). Something outside the harness replaced the package (`killDueToPackageUpdate`), which killed the process; the mechanism was **never established** and an earlier claim that Play Protect did it is withdrawn. The harness kept sampling the restarted process on Home for a further 84.5 min — reported `COMPLETED in 121.4 min`, which was wrong. **New finding N-12: native heap ~20 MB/h inside one AR session** (+22.5 ±1.6 MB/h here; confirmed on `main` by D16). The 84.5 min tail is a valid non-AR soak. Harness now aborts on AR loss — `ar-soak.md` |
| D7 | Navigation soak | `FAILED` | started 05:28:57, stopped 05:40 after 5 samples. **No sample is usable:** Play Protect's dialog held the foreground, so the navigation taps never reached the app and the samples measure a trimmed background process (PSS 163 → 124 MB, threads 82 → 75, both *falling*). Recorded `FAILED` rather than partial because nothing in it can be quoted. The remaining window went to D16 instead |
| D8 | Non-AR soak segment 1 (15 min) | `COMPLETED` | flat after warm-up |
| D9 | Non-AR soak segment 2 | `COMPLETED_WITH_FINDINGS` | ran 50.6 min (00:26–01:17), not the planned 3.4 h — the device was needed for D5. 42.8 min usable after excluding my own AR interference; no meaningful growth outside AR — `continuous-soak.md` |
| D10 | File-descriptor sampling | `COMPLETED` | parallel `run-as` sampler ran alongside D9 (`fd_soak.csv`); the main script records 0 without `run-as` |
| D11 | `largeHeap` behavioural comparison | `PARTIALLY_COMPLETED` | committed Dalvik heap 77.2–77.4 MB with the flag vs 77.2–79.1 MB without — indistinguishable; cap not reachable without model loading |
| D12 | Model import / loading benchmarks | `SKIPPED` | import workflow off-limits; tablet holds real field data. (A realistic 300 k-triangle asset *was* on the device — the APK's test anchor — and was benchmarked on the desktop instead: H12.) |
| D13 | Multi-model stress | `SKIPPED` | depends on D12 |
| D14 | Frame timing under tracking | `SKIPPED` | needs a moving tablet |
| D16 | AR soak, 30 min, cross-build | `COMPLETED_WITH_FINDINGS` | 05:43–06:13, 29.6 min, n = 59, one pid, AR-loss guard active and silent. **Confirms N-12 on `main`**: native +19.4 ±5.8 MB/h, threads flat (−0.73 ±1.99), intervals overlapping the fix build's +22.5 ±1.6 — so `1b24c48e` does not address it. Ran without reinstalling, so it ran on whatever was installed; the APK checksum says `main`, and its `fix2` run tag is therefore **wrong** — `ar-soak.md` §5 |
| D15 | On-device geometry retained-size | `DEFERRED` | gates recommendation 5. No longer blocked on D12: `pin.glb` is already on the device, but reaching the geometry path needs AR navigation (B-1) |

## Desktop benchmarks

| # | Benchmark | Status | Notes |
|---|---|---|---|
| H1 | Synthetic GLB generation, 14 models (18 → 1,002,528 tris) | `COMPLETED` | actual counts verified by re-reading each file |
| H2 | Geometry index build + ray picking | `COMPLETED_WITH_FINDINGS` | G-1; all 14 models exact vs brute force |
| H3 | Surface snapping + concurrent construction | `COMPLETED_WITH_FINDINGS` | G-2, G-3 |
| H4 | Malformed GLB failure injection, 22 fixtures | `COMPLETED` | no defects; 21 rejected, 1 consistent empty mesh |
| H5 | NMEA parse/fuse throughput | `COMPLETED` | ~610 k sentences/s steady state |
| H6 | NMEA hostile-stream robustness | `COMPLETED` | 93 % malformed, zero exceptions, exact fix count |
| H7 | UTM + geodesic throughput and accuracy | `COMPLETED` | 96 nm round-trip; exactly symmetric distance |
| H8 | Database latency, 100 → 50,000 records | `COMPLETED_WITH_FINDINGS` | N-9 |
| H9 | State Plane / geoid / datum / ENU benchmarks | `SKIPPED` | H7 already showed the coordinate layer is not a bottleneck; deprioritised |
| H10 | Logging overhead | `SKIPPED` | lower value than the work that displaced it |
| H11 | JMH microbenchmarks | `SKIPPED` | warmed-loop timing adequate at the measured magnitudes |
| H12 | Real-asset geometry validation (`pin.glb`, 300 k tris) | `COMPLETED_WITH_FINDINGS` | **G-4**; confirms G-1 on real geometry at 1.89× |

## Investigation and remediation

| # | Task | Status | Notes |
|---|---|---|---|
| R1 | Thread owner attribution (JDWP/JDI) | `COMPLETED` | N-2 attributed to ARCore |
| R2 | Filament material provider ownership | `COMPLETED` | N-1 found and fixed, `1b24c48e` |
| R3 | Material provider before/after measurement | `COMPLETED_WITH_FINDINGS` | 3 reps/arm; isolating this commit from the rest of the branch is still single-run (needs the intermediate build) |
| R4 | Session-overlap hypothesis | `COMPLETED` | no effect measured |
| R5 | `startVpsCheck` future hypothesis | `COMPLETED` | confirmed in code, dismissed as cause |
| R6 | ARCore session reuse experiment | `DEFERRED` | needs field validation of anchoring |
| R7 | Path-safety tests for deletion containment | `COMPLETED` | 10 adversarial cases, all passing |
| R8 | Full regression on the fix branch | `COMPLETED` | 2374 tests, 0 failures, 4 skipped; lint, assemble and `checkKotlinAbi` green |
| R9 | Physical-storage validation of the cleaners | `PARTIALLY_COMPLETED` | filesystem premise validated on device (f2fs: symlinks creatable, hard links refused, canonical resolution escapes detected); cleaner code itself still JVM-only — `file-deletion-safety.md` |
| R10 | CI status of the fix branch | `COMPLETED` | **green on `9d3d0690`** (run `46361840764`, both jobs). An earlier run failed on a Robolectric artifact download (**N-10**, 62/62 identical network stacks); D-13 confirmed from the workflow triggers, and **narrowed at 10:13**: `pull_request` is a trigger, so opening PR #36 started a run at once — D-13 is "a push to a feature branch runs nothing", not "CI never runs" |

## Blockers

| id | Status | Impact |
|---|---|---|
| B-1 | `RESOLVED` 01:20 | Device AR navigation. Root cause: the app's task ran `mode=freeform` inside a DeX `Desk` root task, so absolute taps missed. Fixed by `am task resize`. Fifteen approaches recorded in `blockers.md`. |
| B-2 | `WORKED AROUND` 03:10 | `adb install` wedges indefinitely on this host (streamed install); device idle, 201 GB free, no dexopt, no staging dir, while `adb shell` stayed responsive. **Cost ~1.5 h of the window and one matrix attempt** (D5's first run of three pairs); rep 3 was re-run successfully afterwards. Push + on-device `pm install -r` takes ~3 s; harnesses patched (`scripts/bench/lib_install.sh`). |

## Teardown — what the device looked like when testing stopped (07:29)

The brief required the tablet restored to a known, validated build, user data intact, and disposable
benchmark assets removed. Verified rather than asserted:

| Check | Result |
|---|---|
| Installed build | md5 `dd9853f1…` = `apk_base.apk` = **`main` `e565a5a5`** — already the validated build, so **nothing was reinstalled** |
| User data | **coordinates 6, models 2**, `user_version` **15** — unchanged from the pre-session inventory |
| App-internal dirs | all present: `models/ thumbnails/ nmea_recordings/ debug_models/ datastore/ osmdroid/ diagnostics/` |
| Disposable assets removed | `/data/local/tmp/{ab_base.apk, ab_fix.apk, bench_install.apk}`, plus `pp.png` / `pp.xml` from the Play Protect dialog capture |
| Deliberately left alone | `/data/local/tmp/.studio` and `dalvik-cache` — **both predate this session**; removing them would be modifying the tablet beyond what was borrowed |
| App running | no — force-stopped, foreground is the Samsung launcher |
| Host benchmark processes | none |
| Device health | thermal status **0** (AP 36.5 °C, battery 21.3 °C), battery 100 % on USB, `MemAvailable` 7.97 GiB, `adb` round-trip 146–207 ms |

Two notes a reader should have:

**The table above is the 07:29 state, and it is the last device reading in this directory.** The
tablet was disconnected from `adb` some time after 07:33 and is no longer attached, so nothing here
has been re-verified since. That is the expected end state rather than a problem: the app was
force-stopped and confirmed not running, no benchmark or tracing process was left behind, and the
restore had already completed. But no claim about the device should be read as current.

**The reinstall was skipped on purpose.** The device was found on `main` already (see `environment.md`
on the silent revert). Every `pm install -r` replaces the package, kills the process and re-triggers
Play Protect's scan of an unknown app — exactly the disturbance that cost this session a benchmark.
Re-flashing an identical APK would have bought nothing and risked that, so `restore.sh` hashes
first and installs only on a mismatch. It is written to restore if ever run on a device that has
drifted.

**One gap, stated plainly: the tablet's build *before* this session was never recorded.** "Restored
to a known, validated build" is therefore satisfied in the sense that the device is on `main` at
`e565a5a5`, the merge base, which is CI-green and is the build the user's data was last used with —
not in the sense that it was returned to a measured starting state. Capturing the installed APK hash
before the first install should be step one of any future device campaign.

### Post-freeze changes

Two corrections were made after the 07:00 implementation freeze and should be visible as such. Both
are comment/prose only, with no behavioural change:

- `scripts/bench/overnight.py` — the AR-loss guard's comment still named Play Protect as the cause of
  the 04:03 package replacement, a claim withdrawn in the docs two hours earlier. Left alone, it
  would have been the only place in the tree still asserting it.
- this file's D6 row — same withdrawn claim, and it still quoted N-12 as "+21–22 MB/h" from the fix
  build alone rather than ~20 MB/h across both builds.
