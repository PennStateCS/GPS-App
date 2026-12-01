# Test results

Each command below was attempted locally at the starting combined revision. Each exited 1 during wrapper bootstrap, before Gradle ran any task.

| Command after ./gradlew | Local |
| --- | --- |
| -p libs test jacocoTestReport checkKotlinAbi | Blocked |
| -p libs publishAllPublicationsToLocalTestRepository | Blocked |
| -p libs/consumer-check test | Blocked |
| :app:testDebugUnitTest | Blocked |
| :app:createDebugUnitTestCoverageReport | Blocked |
| :app:lintDebug | Blocked |
| :app:assembleDebug | Blocked |

Baseline [46506434012](https://github.com/PennStateCS/GPS-App/actions/runs/46506434012) and [46506433900](https://github.com/PennStateCS/GPS-App/actions/runs/46506433900) concluded successfully at the requested main SHA. No baseline failure was established.

Starting integration [46556632180](https://github.com/PennStateCS/GPS-App/actions/runs/46556632180) passed the GeoKit JVM, JaCoCo, ABI, local publication and consumer job. See the run for Android status and artifacts. Android coverage invokes the Android unit test task, including Robolectric.

Exact aggregate test and skip counts and coverage percentages require report artifact inspection. No counts are inferred from the number of test files. `git diff --check` passed before the corrective commit.

## Corrective run

[46557245193](https://github.com/PennStateCS/GPS-App/actions/runs/46557245193), head `b0ad058c75b2659e4f4caed8b70383bc1376b296`: GeoKit job passed. Android ran 2,408 cases, 2,402 passed, 4 failed, and 2 skipped. Skips were the opt-in DatabaseScaleBenchmark (BENCH_DB_OUT unset) and the GnssGraphTest placeholder. Lint and APK assembly were skipped after unit tests failed. Test XML is in artifact [15444615876](https://github.com/PennStateCS/GPS-App/actions/runs/46557245193/artifacts/15444615876). The initial run's Android job was cancelled when superseded by this revision.

Starting revision JaCoCo report [15442094857](https://github.com/PennStateCS/GPS-App/actions/runs/46556632180/artifacts/15442094857), covered / total:

| Library | Lines | Branches |
| --- | ---: | ---: |
| geokit-ar | 1106 / 1137 | 1326 / 1749 |
| geokit-core | 3448 / 3479 | 3031 / 3566 |
| geokit-gnss | 2963 / 3093 | 2463 / 3002 |
| geokit-models | 2518 / 2550 | 3558 / 4457 |
| geokit-receiver-emlid | 1146 / 1191 | 898 / 1058 |

The JVM smoke test module has no production coverage counters.

## Passing rerun

[46558204806](https://github.com/PennStateCS/GPS-App/actions/runs/46558204806) passed on `bfcb03bcb278230a123328e04b351b6b18b3293a`. The GeoKit job passed JVM tests and JaCoCo across the standalone build, public ABI, local publication and separate published-artifact consumer. Android ran `:app:testDebugUnitTest` via `:app:createDebugUnitTestCoverageReport`, then passed `:app:lintDebug` and `:app:assembleDebug` and uploaded the [debug APK](https://github.com/PennStateCS/GPS-App/actions/runs/46558204806/artifacts/15445910687). Lint reported no fatal errors. The workflow only uploads lint and test XML reports on failure, so the exact warning count and passing-run case/skip counts are unavailable. The fixture-only correction adds or removes no test methods.

Android JaCoCo [report](https://github.com/PennStateCS/GPS-App/actions/runs/46558204806/artifacts/15444547417): 20,234 / 42,301 lines (47.8%), 13,287 / 30,066 branches (44.2%), and 167,947 / 329,267 instructions (51.0%). These are app-wide totals.

Corrective commits:
- `ee3ad71ee3ce50e25a2b31a403c42775ef335195` preserves untouched stored placement axes and cancels stale coordinate markers.
- `bfcb03bcb278230a123328e04b351b6b18b3293a` fixes GNSS fixtures and records the failing run.
