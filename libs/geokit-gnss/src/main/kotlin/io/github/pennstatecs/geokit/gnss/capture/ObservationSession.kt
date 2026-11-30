package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.accuracy.AccuracyEstimator
import io.github.pennstatecs.geokit.gnss.accuracy.UereTable
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.stats.RunningStats
import io.github.pennstatecs.geokit.gnss.log.GnssLog
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Runs a GNSS averaging capture session.
 *
 * The session listens to a stream of fixes, accepts only fixes that satisfy the
 * averaging policy, converts each accepted latitude/longitude/height position to
 * ECEF, and averages the ECEF coordinates.
 *
 * ECEF is used for averaging because latitude and longitude are angular values on
 * an ellipsoid. Averaging them directly can introduce small geometric errors,
 * especially when points are spread out or near coordinate wrap boundaries. ECEF
 * represents each fix as an X/Y/Z position in meters, so the mean is computed in
 * a linear coordinate space before being converted back to latitude, longitude,
 * and ellipsoidal height.
 *
 * Collection pauses by ignoring fixes that are stale, below the required RTK
 * quality, missing ellipsoidal height, or using stale correction data.
 *
 * **Time.** Minimum/maximum duration and the elapsed timer use [monotonicNowMs], so a tablet clock
 * correction mid-capture changes nothing; the wall clock ([wallNow]) only stamps the result's
 * startedAt/endedAt.
 *
 * **Threading.** Not thread-safe: call [start] and [cancel] from one thread, and give [scope] a
 * single-threaded dispatcher (e.g. the main dispatcher or viewModelScope). A session may be started
 * again after it completes or is cancelled; each start begins with a clean quality snapshot.
 */
public class ObservationSession(
    private val scope: CoroutineScope,
    // A plain Flow (not SharedFlow) so callers can pass a provider-filtered stream — e.g. an
    // external capture passes only external-provider fixes. Only Flow operators are used below,
    // so the averaging behavior is unchanged.
    private val fixes: Flow<Fix>,
    private val policy: AveragingPolicy,
    private val uere: UereTable = UereTable(),
    /** Wall clock, for the result's startedAt/endedAt. Injectable for tests. */
    private val wallNow: () -> Instant = Instant::now,
    /** Monotonic clock in milliseconds (never jumps with clock corrections). Injectable for tests. */
    private val monotonicNowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    /**
     * Final admission (on [scope]) of a fix that passed every policy gate, immediately before it changes the average:
     * call `average()` to add it and return true, or return false (without calling it) to exclude it. Upstream filters
     * (height, position reference) only *pre-admit* a fix; this is where a host makes its last check and commits its
     * own state (e.g. an OccupationReferenceGate admission token) atomically with the averaging, under whatever lock
     * its invalidations use. A fix whose admission fails therefore never contaminates the average. `average()` is
     * synchronous, non-blocking and may be called at most once. Default: average every fix.
     */
    private val admit: (fix: Fix, average: () -> Unit) -> Boolean = { _, average -> average(); true },
) {

    /**
     * Public state of the capture session.
     *
     * UI code can observe this state to show capture progress, pause reasons, or
     * the final averaged result.
     */
    public sealed interface State {
        /** Not started yet, or cancelled. */
        public data object Idle : State

        /**
         * Capture is actively accepting fixes that pass the policy gates.
         *
         * The accuracy values shown here are from the most recent accepted fix, not
         * from the final averaged result.
         */
        public data class Capturing(
            val startedAt: Instant,
            val elapsedSec: Int,
            val samples: Int,
            val rtkStatus: String,
            val hAccM: Double?,
            val vAccM: Double?,
            /** Measured horizontal spread of the samples so far (precision-based stop); null with < 2 samples. */
            val spreadHorizontalM: Double? = null
        ) : State

        /**
         * Capture finished and produced an averaged result.
         *
         * [requirementsMet] is true when both the minimum sampling time and the
         * minimum accepted-fix count were satisfied. It is false when the session
         * finished only because the maximum sampling time was reached first — the
         * averaged result is still valid but under-sampled, and the UI should say so.
         */
        public data class Complete(
            val result: CaptureResult,
            val requirementsMet: Boolean
        ) : State

        /** Capture could not continue because the stream failed or became invalid. */
        public data class Paused(val reason: String) : State
    }

    public companion object {
        /** [State.Paused] reason when the maximum duration passed without one accepted fix. */
        public const val TIMEOUT_NO_ACCEPTED_FIXES: String = "timeout_no_accepted_fixes"
        /** Consecutive stale fixes after which the freshness baseline is rebuilt (clock step). */
        internal const val STALE_RESET_COUNT = 5
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    /** Current capture state; starts at [State.Idle]. */
    public val state: StateFlow<State> = _state.asStateFlow()

    /** Counts actual session exclusions, after upstream host filters. Stable reason tokens;
     * one primary reason per rejected fix. Read on the session's owning thread.
     * Retained after completion or cancellation, reset on the next start.
     */
    public val rejectionCounts: Map<String, Long> get() = rejected.toMap()
    private val rejected = linkedMapOf<String, Long>()
    private fun reject(reason: String) {
        rejected[reason] = (rejected[reason] ?: 0L) + 1L
    }

    private var job: Job? = null

    /*
     * Quality snapshot copied from the most recent accepted fix.
     *
     * These fields are reported with the final CaptureResult so the stored point
     * includes the receiver quality, satellite counts, DOP values, accuracy, and
     * correction metadata available at the end of the capture.
     */
    private var lastRtk: RtkStatus? = null
    private var lastSatsUsed: Int? = null
    private var lastSatsVisible: Int? = null
    private var lastHdop: Double? = null
    private var lastVDop: Double? = null
    private var lastPDop: Double? = null
    private var lastHAcc: Double? = null
    private var lastHAccReported = false
    private var lastVAccReported = false
    private var lastVAcc: Double? = null
    private var lastDiffAge: Double? = null
    private var lastCorrectionStationId: String? = null
    private var lastFixTimeUtc: Instant? = null
    private var lastTimestampSource: io.github.pennstatecs.geokit.gnss.model.TimestampSource? = null
    private var lastMultipathIndex: Double? = null
    private var lastStdDevEast: Double? = null
    private var lastStdDevNorth: Double? = null
    private var lastStdDevUp: Double? = null

    /**
     * Starts collecting fixes for the averaging session.
     *
     * Calling start while a session is already active has no effect.
     */
    public fun start() {
        if (job != null) return
        val start = wallNow()
        // Durations (min/max, the elapsed timer) use the monotonic clock: a wall-clock correction
        // mid-capture must neither finish a capture early nor stop it timing out.
        val startMonoMs = monotonicNowMs()
        fun elapsedSec(): Int = ((monotonicNowMs() - startMonoMs) / 1_000L).toInt()
        resetQualitySnapshot()
        rejected.clear()

        /*
         * RunningStats keeps the mean and spread of each ECEF axis without storing
         * every accepted fix. X, Y, and Z are tracked independently.
         */
        val xs = RunningStats(); val ys = RunningStats(); val zs = RunningStats()
        // Local East/North/Up offsets from the first accepted sample, for horizontal/vertical spread.
        val es = RunningStats(); val ns = RunningStats(); val us = RunningStats()
        // Geoid separation N per accepted fix (reported, or ellipsoidal − MSL). MSL is derived at the
        // end as averaged ellipsoidal height − mean N, so altitude − altitudeMsl == N exactly.
        val geoidN = RunningStats()
        var ref: Triple<Double, Double, Double>? = null      // first sample ECEF
        var refLatLon: Pair<Double, Double>? = null
        var samples = 0
        val heights = IntArray(MeasurementOrigin.entries.size)
        val separations = IntArray(MeasurementOrigin.entries.size)
        var lastHorizontalOrigin: MeasurementOrigin? = null
        var lastVerticalOrigin: MeasurementOrigin? = null
        var freshness = FixFreshnessGate(maxAgeMs = policy.maxFixAgeSec * 1_000L)
        var consecutiveStale = 0

        fun spreadH() = if (samples > 1) kotlin.math.sqrt(es.variance() + ns.variance()) else null
        fun spreadV() = if (samples > 1) us.stddev() else null

        /**
         * Completes the session when the requirements are met, or when the maximum duration is
         * reached (requirementsMet = false → the UI reports a timeout and Save stays disabled).
         * Returns true when the session ended. Called for every accepted fix AND once per second, so
         * a capture still times out — or completes — when fixes stop being accepted.
         */
        fun evaluate(elapsed: Int): Boolean {
            val target = policy.horizontalPrecisionTargetM
            val reachedPrecision = target == null || (spreadH()?.let { it <= target } == true)
            val requirementsMet = elapsed >= policy.minDurationSec && samples >= policy.minSamples && reachedPrecision
            if (!requirementsMet && elapsed < policy.maxDurationSec) return false
            if (samples == 0) {
                // Timed out without a single accepted fix: nothing to average.
                job?.cancel(); job = null
                _state.value = State.Paused(TIMEOUT_NO_ACCEPTED_FIXES)
                return true
            }
            val summary = CaptureMeasurementSummary(
                heights[MeasurementOrigin.NMEA.ordinal], heights[MeasurementOrigin.PLATFORM.ordinal],
                heights[MeasurementOrigin.UNKNOWN.ordinal] + heights[MeasurementOrigin.DERIVED_MIXED.ordinal],
                separations[MeasurementOrigin.NMEA.ordinal], separations[MeasurementOrigin.PLATFORM.ordinal],
                separations[MeasurementOrigin.DERIVED_MIXED.ordinal], separations[MeasurementOrigin.UNKNOWN.ordinal],
                lastHorizontalOrigin,lastVerticalOrigin)
            finalize(start, xs, ys, zs, geoidN, samples, requirementsMet, spreadH(), spreadV(), summary)
            return true
        }

        job = scope.launch {
            // 1 s tick: keeps the elapsed timer moving and enforces the timeout even when no
            // fix is being accepted (RTK dropped to Float, receiver disconnected, …).
            launch {
                while (true) {
                    kotlinx.coroutines.delay(1_000L)
                    val elapsed = elapsedSec()
                    (_state.value as? State.Capturing)?.let { _state.value = it.copy(elapsedSec = elapsed) }
                    if (evaluate(elapsed)) break
                }
            }
            fixes
                .filter { fix ->
                    /*
                     * A fix is accepted only when it passes every policy gate:
                     *
                     * - RTK status is at or above the required quality.
                     * - Fix timestamp is recent enough.
                     * - Differential/RTK correction age is still valid.
                     * - Ellipsoidal height exists so the fix can be converted to ECEF.
                     */
                    val rejection = CaptureAdmission.rejection(fix,policy)
                    // Skew-tolerant (see FixFreshnessGate): tablet clock vs GNSS time no longer matters.
                    val freshFix = freshness.isFresh(fix)
                    // A tablet clock step (e.g. network time sync) would make every later fix look
                    // late against the old baseline; rebuild it after a run of stale fixes.
                    if (freshFix) consecutiveStale = 0
                    else if (++consecutiveStale >= STALE_RESET_COUNT) {
                        freshness = FixFreshnessGate(maxAgeMs = policy.maxFixAgeSec * 1_000L)
                        consecutiveStale = 0
                    }
                    when {
                        rejection != null -> { reject(rejection.name); false }
                        !freshFix -> { reject("STALE"); false }
                        else -> true
                    }
                }
                .filter { fix ->
                    // Last check before the accumulators change: the host commits its admission and the averaging
                    // runs inside it (see [admit]); a refused fix leaves every accumulator untouched.
                    var averaged = false
                    val (x, y, z) = Ellipsoid.WGS84.toEcef(fix.latDeg, fix.lonDeg, fix.altEllipsoidalM!!)
                    val ok = admit(fix) {
                        check(!averaged) { "average() called twice" }
                        averaged = true
                        xs.push(x); ys.push(y); zs.push(z)
                    }
                    if (!ok || !averaged) reject("HOST_ADMISSION")
                    ok && averaged
                }
                .onEach { fix ->
                    /*
                     * The accepted geodetic position was converted to ECEF and pushed in the admission step above
                     * (a meter-based 3D coordinate system for averaging).
                     */
                    val (x, y, z) = Ellipsoid.WGS84.toEcef(fix.latDeg, fix.lonDeg, fix.altEllipsoidalM!!)
                    val r = ref ?: Triple(x, y, z).also { ref = it; refLatLon = fix.latDeg to fix.lonDeg }
                    val (rl, rn) = refLatLon!!
                    val (de, dn, du) = LocalEnu(rl, rn).enuFromEcefDelta(x - r.first, y - r.second, z - r.third)
                    es.push(de); ns.push(dn); us.push(du)
                    samples++
                    val origins = fix.provenance?.measurements
                    heights[(origins?.ellipsoidalHeight ?: MeasurementOrigin.UNKNOWN).ordinal]++

                    /*
                     * Keep a quality snapshot from the accepted epoch. The final
                     * CaptureResult stores these as the session's ending quality state.
                     */
                    lastRtk = fix.rtkStatus
                    lastSatsUsed = fix.satsUsed
                    lastSatsVisible = fix.satsVisible
                    lastHdop = fix.hDop
                    lastVDop = fix.vDop
                    lastPDop = fix.pDop
                    val est = AccuracyEstimator.estimate(fix, uere)
                    val h = est.horizontalM; val v = est.verticalM
                    lastHAcc = h
                    // Provenance from the estimator itself (reported vs DOP × UERE), not re-derived here.
                    val reported = est.reported
                    lastHAccReported = reported && h != null
                    lastVAccReported = reported && v != null
                    lastVAcc = v
                    lastHorizontalOrigin = when {
                        h == null -> null
                        lastHAccReported -> origins?.horizontalAccuracy ?: MeasurementOrigin.UNKNOWN
                        else -> MeasurementOrigin.DERIVED_MIXED
                    }
                    lastVerticalOrigin = when {
                        v == null -> null
                        lastVAccReported -> origins?.verticalAccuracy ?: MeasurementOrigin.UNKNOWN
                        else -> MeasurementOrigin.DERIVED_MIXED
                    }
                    lastDiffAge = fix.diffAgeS
                    lastCorrectionStationId = fix.correctionStationId
                    (fix.geoidSeparationM ?: fix.altMslM?.let { fix.altEllipsoidalM!! - it })
                        ?.takeIf { it.isFinite() }
                        ?.let {
                            geoidN.push(it)
                            val origin = if (fix.geoidSeparationM != null) origins?.geoidSeparation ?: MeasurementOrigin.UNKNOWN
                                else MeasurementOrigin.DERIVED_MIXED
                            separations[origin.ordinal]++
                        }
                    lastFixTimeUtc = fix.timeUtc
                    lastTimestampSource = fix.timestampSource
                    lastMultipathIndex = fix.multipathIndex
                    lastStdDevEast = fix.stdDevEastM
                    lastStdDevNorth = fix.stdDevNorthM
                    lastStdDevUp = fix.stdDevUpM

                    val elapsed = elapsedSec()
                    _state.value = State.Capturing(
                        startedAt = start,
                        elapsedSec = elapsed,
                        samples = samples,
                        rtkStatus = fix.rtkStatus.name,
                        hAccM = h,
                        vAccM = v,
                        spreadHorizontalM = spreadH()
                    )

                    /*
                     * Finish when all requirements are satisfied (minimum time, minimum fixes, and the
                     * precision target when one is set), or when the maximum duration is reached (then
                     * requirementsMet is false: the UI flags a timeout and the capture cannot be saved).
                     */
                    evaluate(elapsed)
                }
                .catch { e ->
                    GnssLog.diagnosticError("CAPTURE", "Observation capture failed: session paused", e)
                    _state.value = State.Paused("error: ${e.message}")
                }
                .collect()
        }
    }

    /** Clears the quality snapshot so a reused session never reports a previous capture's values. */
    private fun resetQualitySnapshot() {
        lastRtk = null; lastSatsUsed = null; lastSatsVisible = null
        lastHdop = null; lastVDop = null; lastPDop = null; lastHAcc = null; lastVAcc = null
        lastHAccReported = false; lastVAccReported = false
        lastDiffAge = null; lastCorrectionStationId = null; lastFixTimeUtc = null; lastTimestampSource = null
        lastMultipathIndex = null; lastStdDevEast = null; lastStdDevNorth = null; lastStdDevUp = null
    }

    /**
     * Cancels the current capture and returns the session to Idle.
     *
     * This is for user-initiated cancellation. A completed session is finalized
     * through finalize(), which leaves the state as Complete.
     */
    public fun cancel() {
        job?.cancel()
        job = null
        _state.value = State.Idle
    }

    private fun finalize(
        start: Instant,
        xs: RunningStats, ys: RunningStats, zs: RunningStats, geoidN: RunningStats, samples: Int,
        requirementsMet: Boolean,
        spreadHorizontalM: Double?,
        spreadVerticalM: Double?,
        measurementSummary: CaptureMeasurementSummary,
    ) {
        /*
         * Convert the averaged ECEF coordinate back to latitude, longitude, and
         * ellipsoidal height for storage and display.
         */
        val (lat, lon, h) = Ellipsoid.WGS84.fromEcef(xs.mean(), ys.mean(), zs.mean())
        val meanN = if (geoidN.n > 0) geoidN.mean() else null

        val result = CaptureResult(
            startedAt = start,
            endedAt = wallNow(),
            samples = samples,
            latDeg = lat,
            lonDeg = lon,
            altEllipsoidalM = h,
            ecefStd = Triple(xs.stddev(), ys.stddev(), zs.stddev()),
            rtkStatus = lastRtk,
            satsUsed = lastSatsUsed,
            satsVisible = lastSatsVisible,
            hdop = lastHdop,
            vDop = lastVDop,
            pDop = lastPDop,
            hAccM = lastHAcc,
            vAccM = lastVAcc,
            hAccReported = lastHAccReported,
            vAccReported = lastVAccReported,
            diffAgeS = lastDiffAge,
            correctionStationId = lastCorrectionStationId,
            altMslM = meanN?.let { h - it },
            geoidSeparationM = meanN,
            lastFixTimeUtc = lastFixTimeUtc,
            timestampSource = lastTimestampSource,
            multipathIndex = lastMultipathIndex,
            stdDevEastM = lastStdDevEast,
            stdDevNorthM = lastStdDevNorth,
            stdDevUpM = lastStdDevUp,
            spreadHorizontalM = spreadHorizontalM,
            spreadVerticalM = spreadVerticalM,
            measurementSummary = measurementSummary
        )

        /*
         * Stop collecting after the result is created. Do not call cancel(), because
         * cancel() resets the public state to Idle and would hide the completed result.
         */
        job?.cancel()
        job = null
        _state.value = State.Complete(result, requirementsMet)
    }
}