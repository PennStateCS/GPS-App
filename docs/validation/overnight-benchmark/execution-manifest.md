# Execution manifest

Every benchmark attempted, with its status. A task that did not run is recorded as such rather than
omitted. Statuses follow §7 of the brief.

`scripts/bench/summarize.py --manifest` regenerates the machine-recorded portion from
`manifest.json`; this file is the full picture, including work that did not go through the runner.

## Device benchmarks

| # | Benchmark | Status | Notes |
|---|---|---|---|
| D1 | Environment capture (device, heap, thermal, receiver) | `COMPLETED` | `environment.md` |
| D2 | Schema compatibility check across builds | `COMPLETED` | all builds schema 15; data preserved every install |
| D3 | Cold start × 5, three builds | `COMPLETED` | medians 1306 / 1272 / 1347 ms (base/fix/largeheap); pooled sd 35 ms — no build difference |
| D4 | Idle memory, three builds | `COMPLETED_WITH_FINDINGS` | ~25 MB sample-to-sample variance; not a usable discriminator |
| D5 | AR enter/leave A/B, repeats | `BLOCKED` | **B-1**; one single-run measurement survives, provisional |
| D6 | AR continuous soak | `BLOCKED` | B-1 |
| D7 | Navigation soak | `BLOCKED` | B-1 |
| D8 | Non-AR soak segment 1 (15 min) | `COMPLETED` | flat after warm-up |
| D9 | Non-AR soak segment 2 (3.4 h) | `RUNNING` | ends ~04:00; appended at 07:30 |
| D10 | File-descriptor sampling | `RUNNING` | parallel sampler; main script records 0 without `run-as` |
| D11 | `largeHeap` behavioural comparison | `PARTIALLY_COMPLETED` | committed Dalvik heap 77.2–77.4 MB with the flag vs 77.2–79.1 MB without — indistinguishable; cap not reachable without model loading |
| D12 | Model import / loading benchmarks | `SKIPPED` | import workflow off-limits; tablet holds real field data. (A realistic 300 k-triangle asset *was* on the device — the APK's test anchor — and was benchmarked on the desktop instead: H12.) |
| D13 | Multi-model stress | `SKIPPED` | depends on D12 |
| D14 | Frame timing under tracking | `SKIPPED` | needs a moving tablet |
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
| R3 | Material provider before/after measurement | `PARTIALLY_COMPLETED` | single run; repeats blocked by B-1 |
| R4 | Session-overlap hypothesis | `COMPLETED` | no effect measured |
| R5 | `startVpsCheck` future hypothesis | `COMPLETED` | confirmed in code, dismissed as cause |
| R6 | ARCore session reuse experiment | `DEFERRED` | needs field validation of anchoring |
| R7 | Path-safety tests for deletion containment | `COMPLETED` | 10 adversarial cases, all passing |
| R8 | Full regression on the fix branch | `COMPLETED` | 2374 tests, 0 failures, 4 skipped; lint, assemble and `checkKotlinAbi` green |
| R9 | Physical-storage validation of the cleaners | `PARTIALLY_COMPLETED` | filesystem premise validated on device (f2fs: symlinks creatable, hard links refused, canonical resolution escapes detected); cleaner code itself still JVM-only — `file-deletion-safety.md` |
| R10 | CI status of the fix branch | `COMPLETED` | **green on `9d3d0690`** (run `46361840764`, both jobs). An earlier run failed on a Robolectric artifact download (**N-10**, 62/62 identical network stacks); D-13 confirmed from the workflow triggers |

## Blockers

| id | Status | Impact |
|---|---|---|
| B-1 | `BLOCKED` | Device AR navigation (DeX windowing + unstable layout). Cost D5, D6, D7. Fifteen approaches recorded in `blockers.md`. |
