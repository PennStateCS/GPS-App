# geokit-gnss

`io.github.pennstatecs.geokit:geokit-gnss` · version `GEOKIT_VERSION` (0.1.0-SNAPSHOT) · package `io.github.pennstatecs.geokit.gnss` · Gradle project `:geokit-gnss` in `libs/geokit-gnss`. Part of the [geokit](../README.md) libraries.

Android-free GNSS core for SurReal AR: NMEA 0183 parsing, epoch fusion into position fixes, the
satellite inventory, accuracy estimation, averaged point capture, a TCP NMEA source with automatic
reconnect, NMEA file replay, and receiver antenna geometry. Plain Kotlin/JVM (no Android,
Hilt, Room or app UI types), so it can be reused by other JVM projects and tested on a desktop. It
depends on [`:geokit-core`](../geokit-core/README.md) for the Earth math.

## What it handles

- **NMEA 0183** sentences GGA, RMC, GSA, GSV, ZDA and GST, from any talker (GP, GL, GA, GB, GQ, GN…).
  Checksums are verified, and can be required (`requireChecksum`) so a line cut off when a socket
  drops is rejected.
- **NMEA 4.10** extensions: the GSV signal ID (including the "last SNR omitted" form) and the GSA GNSS
  system ID, so combined `GN` multi-constellation GSA/GSV streams are counted per constellation.
- **Accuracy**: GST error statistics, converted to a 68 % horizontal radius, and MediaTek
  `$..ACCURACY` (e.g. Samsung tablets) as a fallback. If the receiver sends neither, `AccuracyEstimator`
  falls back to DOP × UERE.
- **Vendor sentences** through extra parsers (see [Proprietary sentences](#proprietary-sentences)):
  counted per tag with the latest of each, for diagnostics only. They never change a fix. This module
  knows no vendor; Emlid's EBP/ETC live in [geokit-receiver-emlid](../geokit-receiver-emlid/README.md).
- **Epoch alignment**: GST and GSA arrive after the GGA of the same epoch on Emlid receivers. The
  fuser holds the fix for at most 300 ms so the same epoch's accuracy and DOP are attached. GGA
  quality 0 is never published, and a ZDA whose time doesn't match the epoch is ignored.

Conventions: units in names (`latDeg`, `altMslM`, `diffAgeS`), `null` means unknown (never 0).
`Fix.hAccM` is a **68 % horizontal radius**; vertical accuracy and per-axis standard deviations are **1σ**.

| Package | Contents |
|---|---|
| `io.github.pennstatecs.geokit.gnss.nmea.parse` | `NmeaRegistry`, `DefaultNmeaRegistry` (standard parsers + `extraParsers`), `SentenceParser`, `NmeaFields` (field helpers for vendor parsers), one parser per sentence, and `NmeaFraming` (strict text-only framing + checksum, address, talker-agnostic formatter; independent of parsing, for raw recording, statistics and probes) |
| `io.github.pennstatecs.geokit.gnss.nmea.sentence` | `NmeaSentence`, `FlaggedNmeaSentence`, `GGA`, `RMC`, `GSA`, `GSV`, `ZDA`, `GST`, `ACCURACY` |
| `io.github.pennstatecs.geokit.gnss.bus.adapters` | `NmeaFuser` (+ `FuserTimingStats`, `ExtraSentenceStats`), `GsvMessage`, source contracts (`NmeaSource`, `Startable`, `RawNmeaProvider`, `SourceAdapter`, `SkyProvider`) |
| `io.github.pennstatecs.geokit.gnss.link` | `TcpNmeaSource` (one TCP connection per start, dead-link detection, GST hold ticker), `ReconnectingNmeaAdapter` (exponential-backoff reconnect, health checks, sky, per-fix stamping hook), `LinkLog` / `GnssLinkLog` / `LinkLogLevel` (connection lines with keyed throttles) |
| `io.github.pennstatecs.geokit.gnss.link.probe` | `NmeaTcpProbe` (one-shot "is there an NMEA receiver on host:port?" test on its own socket), `NmeaProbeConfig`, `NmeaProbeResult` / `NmeaProbeVerdict` / `NmeaProbeEnd` / `NmeaProbeCounters`, `NmeaProbeClassifier` + `NmeaLineClass` (framing → checksum → parser support → position) |
| `io.github.pennstatecs.geokit.gnss.replay` | `NmeaLineSource`, `ReplayAdapter` (lines → `NmeaFuser` → fixes tagged `Provider.REPLAY`, and sky) |
| `io.github.pennstatecs.geokit.gnss.receiver` | `ReceiverDevice`, `ReceiverDiscovery`, `DiscoveredReceiver`, neutral status models, `AccuracyClass`, `ReceiverCapabilities`, `AntennaGeometry` (pole / camera heights + phase-centre offset) |
| `io.github.pennstatecs.geokit.gnss.model` | `Fix`, `RtkStatus`, `Provider`, `TimestampSource`, `SkySnapshot`, `SatInfo`, `SkyGeometry`, `Constellation`, `FixSnapshot` |
| `io.github.pennstatecs.geokit.gnss.satellites` | `SatelliteInventory` (smoothed SNR, used flags, stale eviction → `SkySnapshot`) |
| `io.github.pennstatecs.geokit.gnss.accuracy` | `AccuracyEstimator`, `UereTable`, `VerticalAccuracyValidity` (invalid markers such as 999 m; `classify(vAccM, stdDevUpM)` for snapshots), `CorrectionAgeMonitor` + `CorrectionAgeState` (correction-age classification with fail-closed hysteresis; every threshold is the caller's) |
| `io.github.pennstatecs.geokit.gnss.height` | `ReceiverHeights` (receiver H with model unknown, N, h = H + N trust status; see docs/geodesy/rs4-nmea-heights.md) |
| `io.github.pennstatecs.geokit.gnss.datum` | `FixDatum` (`ITRF2014`, `NAD83_2011`), `FixDatumNormalizer` (receiver output → WGS84 / ITRF2014) |
| `io.github.pennstatecs.geokit.gnss.capture` | `ObservationSession` (averaging; with fresh corrections required, an epoch without a correction age is rejected), `AveragingPolicy`, `CapturePreset`, `CaptureResult` (incl. `hAccReported` / `vAccReported`: receiver report vs DOP × UERE estimate), `FixFreshnessGate`, `GnssCaptureSettings`; admission filters composed in front of the session: `HeightAdmission` (invalid vertical accuracy rejects the whole epoch, structured transitions) and `EpochReference` + `ReferenceEvidence` + `OccupationReferenceGate` (antenna and pole-tip epochs never averaged together; vendor modules supply the evidence) |
| `io.github.pennstatecs.geokit.gnss.time` | `HostClockOffset` + `HostClockObservation` (host wall clock − GNSS time for ZDA / provider timestamps; device-derived or unknown timestamps make no offset claim; includes delivery latency, not hardware clock error) |
| `io.github.pennstatecs.geokit.gnss.log` | `GnssLog`, `GnssLogger`, `NmeaDebugSampler` (periodic raw-sentence samples in debug traces) |

## Feeding it

```kotlin
val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true)
val sky = SatelliteInventory()
val fuser = NmeaFuser(
    provider = Provider.EXTERNAL_TCP,
    registry = registry,
    onFix = { fix -> println("${fix.latDeg}, ${fix.lonDeg} ${fix.rtkStatus} ±${fix.hAccM} m") },
    onGsv = { gsv -> val snapshot = sky.consume(gsv) /* satellites in view */ },
)

socket.bufferedReader().forEachLine(fuser::accept)   // one reader thread, in stream order
// From a ~100 ms timer: release a fix held for its GST once 300 ms have passed.
fuser.flushIfStale()
// At the end of finite input (a log file):
fuser.flush()
```

Threading: feed `accept` from one thread in stream order. The fuser's state is guarded by a lock,
so `flushIfStale`, `flush`, `reset` and the stats getters may run on other threads. `onFix` and
`onGsv` are called synchronously while that lock is held, so keep them short and non-blocking.
`NmeaRegistry.parse` is thread-safe. `SatelliteInventory`, `FixFreshnessGate` and
`ObservationSession` are not: use each from one collector.

## Proprietary sentences

The fuser uses GGA, RMC, GSA, GSV, ZDA, GST and `$..ACCURACY`. A receiver's own sentences plug in as
extra parsers, from the receiver's module:

1. A sentence type implementing `NmeaSentence` (its `tag` is the part after the two-letter talker,
   e.g. `"EBP"` for `$GNEBP`). Implement `FlaggedNmeaSentence` instead if some property should be
   remembered for the whole stream (`diagnosticFlags`, e.g. "had an orientation payload").
2. A `SentenceParser` for it. `NmeaFields.latitude` / `longitude` / `finiteDouble` read fields exactly
   like the standard parsers.
3. Hand the parsers, keyed by tag, to `DefaultNmeaRegistry.create(extraParsers = …)` (an extra parser
   with a standard tag replaces the standard one) and to `ReplayAdapter(extraParsers = …)` so recorded
   logs replay the same way.

Unregistered sentences are dropped by the registry. Every registered sentence that doesn't feed a fix
is recorded by the fuser, under its lock: `NmeaFuser.extraSentenceStats` (also
`NmeaSource.nmeaExtraStats()`) is an `ExtraSentenceStats` snapshot with `countByTag`, `latestByTag`
and `flagsByTag` (the union of flags seen), plus `count(tag)`, `seen(tag)`, `latest<T>(tag)` and
`flagSeen(tag, flag)`. `reset()` clears it. A receiver module usually adds a typed view on top
(geokit-receiver-emlid: `EmlidNmea.parsers` and `EmlidNmeaDiagnostics.from(stats)`).

## Connecting to a receiver over TCP

`TcpNmeaSource` makes one connection per `start()` and reads until the receiver closes it, two read
timeouts pass in silence (about 10 s: a half-open link), or `stop()` is called. `ReconnectingNmeaAdapter`
owns it: it waits up to 10 s for the first data, then checks every second that the link is up and that
data arrived in the last 30 s, and reconnects with backoff 1 s doubling to 30 s (+ up to 0.5 s jitter).

```kotlin
val log = GnssLinkLog()   // or your own LinkLog; share one between the source and the adapter
val source = TcpNmeaSource(
    scope = scope,
    endpoint = { "192.168.42.1" to 9001 },          // asked on every attempt; null = not configured
    registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true),
    onLine = { line -> /* raw sentence, before parsing */ },
    linkLog = log,
)
val adapter = ReconnectingNmeaAdapter(
    scope = scope, nmea = source, inv = SatelliteInventory(),
    stampFix = { fix -> fix.copy(receiverLabel = "Emlid Reach RS2+") },   // optional
    linkLog = log,
)
adapter.start()
scope.launch { adapter.fixes.collect { fix -> /* ... */ } }
scope.launch { adapter.connectionState.collect { state -> /* CONNECTING, CONNECTED, ... */ } }
adapter.reconnectNow("receiver changed")   // drop and reconnect, e.g. after a new host is saved
adapter.stop()
```

**Lifecycle and provenance (verified 2026-11-29).**
- One socket owner per attempt; it is closed on every path: connect failure, remote close, read error, `stop()`, and
  cancellation of the owning scope (a child coroutine closes a socket blocked in `connect`/`read` at once).
- Connection generations: `start()` and `stop()` each advance the generation; a line from a stopped reader is never
  fused, and a fix is published only while the connection that **delivered its GGA** is current.
- Each GGA's original **arrival** (`FixProvenance.arrivalMonotonicMs`, the source's `monotonicNowMs` when the line
  was read) and **connection generation** are recorded at ingestion (`NmeaFuser.accept(line, arrivalMonotonicMs,
  connectionGeneration)`) and kept through a GST hold, release by the next epoch / the 300 ms timer / end of stream,
  datum normalisation and copies. Distinguish: arrival (host monotonic, when the line was read) ≠ publication
  (when the fuser released it) ≠ `Fix.timeUtc` (GNSS UTC epoch) ≠ processing time ≠ wall clock. Use the same
  monotonic clock for the source and any association logic (the Emlid associator).
- Host callbacks (`onLine`, `onTaggedLine`, `onConnectionGeneration`) are synchronous, run outside the lifecycle
  lock (generation-checked) and are isolated: an exception, including a `CancellationException` thrown by host code,
  is logged and never skips cleanup or keeps a sentence from the fuser. Keep them short.
- Reading: `BoundedNmeaLines` ends records at LF, CRLF or a lone CR; keeps a partial record, an oversized state and
  a pending CR across socket timeouts; discards records over 4096 characters (counted separately from empty lines);
  memory is bounded by that limit. Two read timeouts in silence, or a stream with no `$` sentence for the same time
  (e.g. continuous garbage), end the connection.
- Measured development baseline (opt-in `GEOKIT_BENCH=1`; OpenJDK 21, 20 CPUs): ~0.7 M lines/s through
  `BoundedNmeaLines`, ~0.3 M GGA/s through `NmeaFuser.accept` — far above receiver rates.

**Capture admission.** `ObservationSession(..., admit = { fix, average -> ... })` offers each fix that passed the
policy gates for final admission immediately before the average changes: call `average()` and return true, or return
false. A host commits its own state (e.g. an `OccupationReferenceGate` admission token) and averages in one step,
under the lock its invalidations take, so a refused or stale admission never contaminates the average.

Replay works the same way: `ReplayAdapter(scope).apply { load(myLineSource); start() }`, where
`myLineSource` is any `NmeaLineSource` (a file, a test resource). Its fixes are `Provider.REPLAY`.

## Testing a receiver before switching to it

`NmeaTcpProbe` answers "does host:port stream NMEA this pipeline can read?" without touching a live source: it opens
its own short-lived socket, reads for an observation window and classifies each line with `NmeaProbeClassifier` over
the registry you pass (use the live configuration, with your receiver's extra parsers, so the probe accepts exactly
what the live stream accepts). It ends early on a position or on an explicit no-fix GGA/RMC. Reachability never
needs a fix or RTK.

```kotlin
val probe = NmeaTcpProbe(
    registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = vendorParsers),
    config = NmeaProbeConfig(connectTimeoutMs = 4_000, observationWindowMs = 5_000, readTimeoutMs = 3_000),
)
val result = probe.probe("192.168.42.1", 9001)          // suspend; blocking I/O runs on Dispatchers.IO
when (result.verdict) {
    NmeaProbeVerdict.NMEA_WITH_POSITION, NmeaProbeVerdict.NMEA_WITHOUT_POSITION -> /* reachable */ Unit
    else -> println("${result.verdict} after ${result.end}: ${result.counters}")
}
```

Verdicts: `CONNECTION_FAILED`, `CONNECTED_NO_DATA`, `NMEA_WITH_POSITION`, `NMEA_WITHOUT_POSITION` (explicit no-fix or
only sentences without a position), `UNRECOGNISED_NMEA` (well framed, checksum OK, the registry returned no sentence:
no parser for the type *or* the parser rejected the fields; the registry does not tell these apart),
`BAD_CHECKSUM`, `MALFORMED_NMEA`, `NON_NMEA_DATA` (binary or other text; never claimed to be RTCM) and `READ_FAILED`
(a read failed before any data; with data, the verdict comes from the data and `end == READ_FAILED`). Precedence:
position, valid without position, unrecognised, bad checksum, malformed, non-NMEA, no data.

Safety: cancelling the caller closes the socket at once (ending a blocking connect or read) and rethrows the
`CancellationException`; each read is bounded by `SO_TIMEOUT` = min(read timeout, time left) and the window by a
monotonic deadline; bytes are read in chunks with a per-line length limit and total byte/line limits, so binary or
garbage input cannot grow memory; the socket is closed on every path. Host-name resolution happens before the connect
timeout applies (pass an IP address). The probe does not log: `NmeaProbeResult` carries the counters, why reading
stopped (`NmeaProbeEnd`) and the failure, and the host writes its own line. SurReal AR's `SocketReceiverProbe` is a
thin adapter over it (its timings, the live registry, its own result labels and the Emlid HTTP check).

## Receiver datum

A receiver on an RTK network in the US usually outputs NAD83(2011), about 1–1.5 m from WGS84. Map
SDKs, ARCore and stored captures want WGS84, so normalise each fix once as it enters the feed:

```kotlin
val wgs84Fix = FixDatumNormalizer.toWgs84(fix, FixDatum.NAD83_2011)   // ITRF2014 returns the same Fix
```

The conversion is the inverse ITRF2014 → NAD83(2011) Helmert from geokit-core at the fix's own epoch
(decimal year of `timeUtc`); converting back for display round-trips to < 0.1 mm. The ellipsoidal
height moves with the position (null stays null); the receiver's MSL height is kept and the geoid
separation recomputed. SurReal AR applies it to external receivers when Settings → Coordinates →
External Receiver Datum is NAD83(2011).

## Antenna geometry

`AntennaGeometry(poleHeightM, cameraBelowArpM, phaseCenterOffsetM)` gives `captureOffsetM` (mark →
phase centre, subtracted from a captured height) and `antennaAboveCameraM` (for AR placement). Heights
are measured to the antenna reference point; the phase-centre offset per receiver model comes from
the receiver module (Emlid: `EmlidReachModel` in geokit-receiver-emlid).

## Logging

The module never logs by itself. Install a `GnssLogger` once at startup, before any source starts:

```kotlin
GnssLog.install(object : GnssLogger {
    override val enabled = true                      // produce throttled debug traces
    override fun d(tag: String, message: String) = println("D/$tag: $message")
    override fun i(tag: String, message: String) = println("I/$tag: $message")
    override fun w(tag: String, message: String, throwable: Throwable?) = println("W/$tag: $message")
    override fun e(tag: String, message: String, throwable: Throwable?) = println("E/$tag: $message")
    override fun diagnostic(tag: String, message: String, level: DiagnosticLevel, throwable: Throwable?) =
        println("DIAG-$level/$tag: $message")
    private val last = java.util.concurrent.ConcurrentHashMap<String, Long>()
    override fun isDue(key: String, intervalMs: Long): Boolean {
        val now = System.nanoTime() / 1_000_000
        val prev = last[key]
        return (prev == null || now - prev >= intervalMs).also { if (it) last[key] = now }
    }
    override fun trace(area: String, message: String) = println("[$area] $message")
})
```

Without one, everything goes to `GnssLogger.NoOp`. `diagnostic` is for events the host keeps in an
exportable log, and never carries coordinates. Debug traces (`GnssLog.every`) are inline and throttled
per key, so they cost one volatile read when disabled. In SurReal AR, `AndroidGnssLogger` sends the
calls to logcat, the diagnostics log and the debug-only `GnssDebug` tag.

The TCP source, the reconnecting adapter and replay also take a `LinkLog` for their connection and
replay lines (connect, retry, dead link, replay started). The default `GnssLinkLog` writes them through
`GnssLog.diagnostic*` with its own throttles; SurReal AR passes `DiagnosticsLinkLog`, which writes to
its diagnostics logger.

## Receivers it is tested against

- **Emlid Reach RS4**: real captures in `src/test/resources/nmea/`. `reach_nmea_capture.txt` is the
  standard stream (RTK Fixed, GST, EBP, timestamp-only ETC). `reach_nmea_withimu.txt` adds ETC
  orientation payloads. Here they replay without the Emlid parsers (EBP/ETC are just unknown);
  geokit-receiver-emlid's tests replay the same files with them.
- **Emlid Reach RS2+**: `reach_nmea_rs2_capture.txt` (RTK Float, GST, EBP, no ETC). All three
  captures send separate GP/GL/GA/GB GSA.
- **Samsung SM-X940** tablet internal GNSS sentences: decimal SNR in GSV, no GST,
  `$GNACCURACY`. These are covered in the GSV, fuser and accuracy tests.

`ReplayAdapterTest` replays them here. `NmeaFixtureGoldenTest` pins the complete fused output of each
capture (every `Fix`, GSV epoch and sky snapshot, hashed, plus the final timing stats) to
`src/test/resources/golden/`; regenerate with `GEOKIT_WRITE_GOLDEN=1` only after an intended change. The app's logging tests use them too (the app adds this
folder as a test-resource directory).

## Using it from another Gradle project

For now, include the geokit build (`libs/` of a checkout or submodule of this repository) as a
composite build; it needs no Android SDK. `geokit-core` comes along transitively. See
[Using geokit from another Gradle project](../README.md#using-geokit-from-another-gradle-project).

```kotlin
// settings.gradle.kts of the other project
includeBuild("GPS-App/libs")
// build.gradle.kts
dependencies { implementation("io.github.pennstatecs.geokit:geokit-gnss") }
```

Publishing through JitPack or GitHub Packages may come later; it is not set up yet.

## Build and test

```
cd libs
..\gradlew.bat :geokit-gnss:build    # compiles and runs the module's tests, without Android
```

From the repository root: `.\gradlew.bat :libs:geokit-gnss:test`.

## Licence

GPL-3.0, like the rest of the repository (see the repository `LICENSE`). Runtime dependencies are
`:geokit-core` and kotlinx-coroutines-core (Apache-2.0).


### RTCM3 and NTRIP metadata

`rtcm.Crc24Q`, `Rtcm3` and `RtcmStreamDecoder` support transport CRC, single-frame encoding/decoding and incremental bounded framing with resynchronization diagnostics. Message type is a 12-bit identifier only, not semantic validation. Reset decoder on connection changes. `ntrip.NtripSourceTableParser` reads decoded STR source-table records and reports missing termination/malformed entries; HTTP transport, credential handling, correction streaming and message-body decoding are not implemented. No receiver behavior changes.


### Synthetic GNSS test streams

`NmeaWriter` frames arbitrary printable sentence bodies and generates GGA/RMC with explicit UTC, quality, heights and optional fields. `SyntheticGnss.epochs` generates deterministic lazy stationary or constant-velocity local ENU scenarios with seeded independent Gaussian noise and caller-defined quality/correction age transitions. `SyntheticEpoch.nmea` requires explicit synthetic geoid separation for MSL height; missing separation leaves height unknown. All output is synthetic test data; no live provider is activated. Consumers can feed lines to their existing replay or parser tests.


### Extended synthetic scenarios

`WaypointGnss` interpolates timed ENU waypoints and holds the final position, with deterministic stationary Gauss–Markov noise and independent linear drift per axis. Noise persists during no-fix epochs. `NmeaWriter.gst` generates explicit reported accuracy fields, without inferring them from scenario noise. `NmeaFaultSchedule.apply` schedules finite virtual-time line deliveries with drop, delay, duplication and checksum corruption; use the resulting timestamps to drive test clocks, not live sockets. No simulator is registered as a production source. Verified 2026-11-29 (see below).


`WaypointGnss.epochsWithErrors` additionally accepts cumulative bias steps (including during outages) and an optional full ENU stationary noise covariance. `ReceiverScenario` models tagged connect, disconnect and line events, including intentionally stale deliveries; the versioned text codec serializes the resulting trace, not arbitrary scenario callbacks. `ReceiverScenarios` provides small reconnect and clock-discontinuity traces; callers supply the wire sentences. This is offline test infrastructure only.


### Simulation: verified behaviour and limits (2026-11-29)

Independently checked against NumPy / SciPy references (`tools/simulation/gen_simulation_vectors.py`, byte-reproducible
fixtures in `src/test/resources/simulation/`) and analytic examples. Synthetic test data only: no field accuracy.

- **Frames.** Trajectories are local ENU (metres) about the scenario origin, converted with geokit-core `LocalEnu`;
  heights are ellipsoidal (≈7.8 cm drift from height+up at 1 km from the origin). Speed and course always describe
  the truth velocity (noise, drift, steps and outliers never change them); course is measured from the **origin's**
  north, so it differs from the local geodetic bearing by the meridian convergence and stays within RMC's 0.005°
  resolution up to ≈550 m / tan φ from the origin (≈556 m at 45°, ≈98 m at 80°). After the final waypoint the
  position holds and velocity is zero.
- **Noise.** First-order Gauss–Markov per epoch, e[k] = α e[k−1] + √(1−α²) L z[k], α = exp(−Δt/τ) (τ = 0: white),
  stationary from the first epoch, innovation computed as √(−expm1(−2Δt/τ)) (no cancellation for long τ). Optional
  full ENU covariance via a diagonally pivoted Cholesky in correlation space: singular and near-singular PSD matrices
  are accepted (a residual ≤ 1e-12 is treated as zero — variance is never added), indefinite ones rejected.
  Validated over 14 experiments × 20 000 independent realisations (504 checks, Bonferroni z = 5.2): means, variances,
  cross-covariances and autocorrelation at several lags agree with exp(−kΔt/τ) and Σ; factor reconstruction ≤ 9.5e-13.
  Seeds: `java.util.Random` seeds that differ by small amounts give correlated first draws — use well-mixed seeds for
  independent realisations.
- **Deterministic errors.** Drift (linear per axis), persistent bias steps (cumulative, from their time on, including
  outages), opt-in transient outliers (exactly one epoch) and noise are measurement errors distinct from truth motion;
  noise and drift evolve during no-fix epochs; caller collections are copied. `epochList` gives Java-friendly lists.
- **NMEA writer.** Checksums, hemispheres, minute rounding, midnight, knots, RMC year limits and locale independence
  verified with parser round trips; positive values that would round to zero (HDOP, GST σ) are rejected rather than
  written as 0; every line is ≤ `MAX_LINE_LENGTH` = 4096 (the `BoundedNmeaLines` limit; a 7-decimal GGA is ≈86
  characters, above NMEA 0183's 82). `gstFromCovariance` writes a 1σ GST ellipse consistent with a horizontal
  covariance; `gst` still allows deliberately misleading reported accuracy.
- **Faults.** `NmeaFaultSchedule` acts on sentences (drop, delay, duplicate, checksum corruption that always changes a
  valid checksum and never the body); output is a stable sort by delivery time. `applyToScenario` applies faults to
  LINE events only, keeps each copy's original connection generation and never touches CONNECT / DISCONNECT.
- **Traces.** `GEOKIT-NMEA-TRACE-1`: ASCII, LF line ends (CRLF accepted), canonical decimals, deterministic bytes;
  `decode` has configurable limits (default 16 Mi characters, 1 000 000 events) for untrusted input. Intentionally
  malformed NMEA payloads are preserved. It is an event trace, not an executable scenario; a replay harness lives in
  geokit-receiver-emlid tests.

