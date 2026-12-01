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
