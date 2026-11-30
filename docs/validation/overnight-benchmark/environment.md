# Environment

Recorded so every measurement in this directory can be attributed to a specific device, build and
toolchain.

## Device

| | |
|---|---|
| Model | Samsung **SM-X940** (`gts12uwifi`), tablet |
| OS | Android **17**, SDK **37**, build `CP2A.260605.016.X940XXU1AZH3` |
| CPU | arm64-v8a, 8 cores (CPU part `0xd8b`) |
| RAM | 11,739,588 kB (≈11.2 GiB); 12,582,908 kB zram swap |
| Display | 1848 × 2960 @ 280 dpi, used in landscape (2960 × 1848) |
| Storage | `/data` 223 G, 201 G free |
| Java heap | `heapgrowthlimit` **256m**, `heapsize` 512m, `heapstartsize` 8m |
| Connection | wireless ADB (`adb-R5GL82C2R6X-…_adb-tls-connect._tcp`) |
| Power | USB powered / charging throughout the soak |
| Thermal at start | status 0, AP 36.5 °C, SKIN 25.9 °C |
| **Window mode** | **Samsung DeX active** — the cause of blocker B-1 |

### Installed components

| | |
|---|---|
| Google Play Services for AR | **1.57.262640293** |
| App package | `app.surrealar`, versionName `1.0-dev`, versionCode 1 |
| First install | 2026-11-19 11:17:56 (unchanged across every reinstall — user data preserved) |
| Room schema | 15 on every build tested |
| Existing user data | 6 coordinates, 2 models (`surreal-test-cube-1m.glb` ×2, 122 kB each) |

### Receiver

Emlid Reach **RS2+** over TCP, streaming throughout: RTK **Fix**, 24–27/27 satellites, HDOP 0.5–0.7,
base 1116, ~45–46 NMEA sentences/s. Its configuration was not modified.

## Builds under test

| arm | branch | commit | APK sha256 (first 16) | size |
|---|---|---|---|---|
| `base` | `main` | `e565a5a5` | `623b67e1ddd09281` | 73,730,434 B |
| `fix` | `fix/filament-material-provider-leak` | `1b24c48e` | `feb0bd63bd9deede` | 74,601,674 B |
| `largeheap` | `exp/large-heap` | `33068729` | `afa4cf3e2c4640b4` | 74,601,650 B |

All `debug`, signed with the committed shared debug keystore, installed with `adb install -r` so
application data is preserved in place.

## Toolchain

| | |
|---|---|
| AGP | 9.5.1 |
| Kotlin | 2.4.21 |
| JDK | OpenJDK 21.0.1 LTS |
| Python | 3.15.2 |
| compileSdk / targetSdk / minSdk | 37 / 36 / **24** |
| Filament | **1.81.0** |
| ARCore client | 1.57.0 |
| Play Services Location / Maps | 21.4.0 / 20.1.0 |

`minSdk 24` against Filament 1.81.0 is the pairing behind defect D-9 in the branch audit
(`java.nio.file` requires API 26) and behind the material-provider ownership defect N-1, since the
`UbershaderProvider` API was read from this exact AAR version.

## Host

Windows 11 Education 26200, Git Bash for shell work, PowerShell for Gradle (per `CLAUDE.md`).
Desktop JVM benchmarks ran on this host and are **not** device numbers.

## Measurement caveats that apply throughout

- Idle process PSS varied by ~25 MB between consecutive samples of an untouched app, and the Java
  heap swung 35–59 MB. No conclusion here rests on a single sample.
- `dumpsys meminfo` reports the *committed* Dalvik heap, not `Runtime.maxMemory()`, so the
  `largeHeap` experiment could not be confirmed by it.
- File-descriptor counts require `run-as`; the main soak script records 0 and a parallel sampler
  (`fd_soak.csv`) carries the real figures.
- Robolectric SQLite ≠ Android SQLite; desktop HotSpot ≠ Android ART.
- **Repeated AR runs exhaust device memory, which corrupts later measurements.** Each benchmarked
  AR run left the app resident at ~537 MB and the runner did not stop it between cells. After four
  cells the tablet was down to **1.0 GB free of 11.4 GB with 1.5 GB swapped out**, load average 26
  on 8 cores at 711 % idle — IO thrash, not compute. In that state `adb install` wedged and the
  runner process took 59 minutes to exit. The harnesses now call `reclaim_memory` (force-stop plus
  `am kill-all`, neither of which clears user data) before each cell; with it, the device held
  ~7 GB available across a run. **Treat any device figure taken late in a long unguarded sequence
  as suspect**, and note that `base2`'s negative PSS growth was measured under this pressure.
- **`adb install` is not reliable on this host** (blocker B-2). It wedges indefinitely on the
  streamed-install path while `adb shell` stays responsive; `adb push` plus on-device
  `pm install -r` completes in ~3 s. See `scripts/bench/lib_install.sh`.
