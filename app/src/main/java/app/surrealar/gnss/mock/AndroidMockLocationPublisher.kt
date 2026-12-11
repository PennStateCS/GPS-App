package app.surrealar.gnss.mock

import android.annotation.SuppressLint
import android.content.Context
import android.location.Criteria
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.repository.SettingsRepository
import app.surrealar.gnss.bus.FixSwitchboard
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyStatus
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity
import io.github.pennstatecs.geokit.gnss.capture.FixFreshnessGate
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.GnssFeedTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Publishes active external GNSS fixes as Android mock GPS locations so that other
 * Android location clients can receive the external receiver's position through the
 * standard Android location stack.
 *
 * ## Setup required by the user
 * 1. Enable Developer Options on the Android device.
 * 2. Select this app as the "Mock location app" in Developer Options → Select mock location app.
 * 3. Enable this feature in Settings → GNSS Receiver → Advanced.
 *
 * ## ARCore note
 * Publishing mock locations via the Android location stack may allow ARCore to receive
 * the external receiver's position during Geospatial API initialization. ARCore still
 * performs its own camera/sensor/VPS fusion; it does not use Android location directly
 * for pose tracking. Enabling this feature does not override ARCore's camera pose and
 * does not guarantee centimeter-level accuracy in AR rendering.
 *
 * ## What is and is not published
 * - Only external GNSS fixes (Provider != INTERNAL) are published.
 * - Internal device GPS fixes are never re-published as mock locations.
 * - Stale fixes (older than [MAX_FIX_AGE_MS]) are dropped.
 * - Invalid coordinate values are dropped.
 * - Duplicate timestamps are dropped to avoid flooding.
 *
 * ## Lifecycle
 * Call [start] once with a long-lived [CoroutineScope] (e.g. application scope).
 * The publisher observes both the enabled setting and the fix stream; it tears down
 * the test provider automatically when the setting is disabled or [stop] is called.
 */
class AndroidMockLocationPublisher(
    private val context: Context,
    private val fixSwitchboard: FixSwitchboard,
    private val settingsRepo: SettingsRepository,
    /**
     * Phase 4 WP C: true while the receiver's positions are (or may be) its tilt-compensated pole tip (RS4 /
     * RS4 Pro). The injected altitude is the camera's, derived from the ANTENNA height (antennaAboveCameraM); a
     * pole-tip height would put the camera roughly a pole length too low, so the altitude is left out then
     * (no new calibration maths). Latitude/longitude are still published.
     */
    private val heightsMayBePoleTip: () -> Boolean = { false },
) {

    private val locationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var publishJob: Job? = null
    private var providerAdded = false
    /** Set while paused for no live fix: GNSS time of the last fix before the pause (collector only). */
    private var pausedAfterUtc: Instant? = null
    private var lastPublishedUtc: Instant = Instant.EPOCH
    /** Settings → AR Display → Antenna Height Above Tablet (m); subtracted from the injected altitude. */
    @Volatile private var antennaAboveCameraM: Double = 0.0

    private val _errorEvents = MutableSharedFlow<MockLocationError>(extraBufferCapacity = 8)

    /**
     * Emits when the mock location test provider cannot be set up, typically because
     * this app has not been selected as the mock location app in Developer Options.
     */
    val errorEvents: SharedFlow<MockLocationError> = _errorEvents.asSharedFlow()

    /**
     * True while the AR screen is open. ARCore Geospatial localizes from Android location, so with an
     * external receiver selected AR publishes the receiver's fixes as mock locations automatically,
     * even when the user has not turned on the Settings toggle. In-memory only (never persisted).
     */
    private val arSessionActive = MutableStateFlow(false)

    /** Called by the AR screen on resume (true) / pause (false). */
    fun setArSessionActive(active: Boolean) {
        if (arSessionActive.value != active) {
            DiagnosticsLogger.i("GNSS", "Mock location ${if (active) "auto-enabled: AR session active" else "auto-enable released: AR session inactive"}")
        }
        arSessionActive.value = active
    }

    /** Start observing the fix stream and publishing mock locations while enabled. */
    fun start(scope: CoroutineScope) {
        if (publishJob?.isActive == true) return
        removeLeftoverTestProvider()
        publishJob = scope.launch {
            combine(
                settingsRepo.mockLocationEnabled,
                arSessionActive,
                settingsRepo.locationSource,
                // Receiver page antenna setup: phase centre above the tablet camera.
                settingsRepo.gnssReceiverSettings.combine(settingsRepo.externalReceiverProfile) { receiver, profile ->
                    app.surrealar.settings.model.AntennaSetup.resolve(receiver, profile).antennaAboveCameraM
                },
                // fixStale: the switchboard saw no fix for 10 s (receiver off / out of range).
                fixSwitchboard.fixes.combine(fixSwitchboard.fixStale) { fix, stale -> fix to stale }
            ) { userEnabled, arActive, locationSource, aboveCameraM, fixAndStale ->
                antennaAboveCameraM = aboveCameraM
                Triple(userEnabled || arActive, locationSource, fixAndStale)
            }
            .collect { (mockEnabled, locationSource, fixAndStale) ->
                val (fix, fixStale) = fixAndStale
                if (!mockEnabled || locationSource != LocationSourceType.EXTERNAL) {
                    if (providerAdded) {
                        DiagnosticsLogger.i(DIAG, "Mock location publishing stopped: " +
                            if (locationSource != LocationSourceType.EXTERNAL) "source not external source=$locationSource" else "turned off")
                    }
                    pausedAfterUtc = null
                    teardownProvider()
                    return@collect
                }
                if (fixStale) {
                    // Don't leave the last position standing as the device's live GPS: remove the test
                    // provider (other apps see no fix / the real GPS) until a live fix returns.
                    if (providerAdded) {
                        DiagnosticsLogger.w(DIAG, "Mock location paused: no live fix from the receiver, test provider removed")
                        teardownProvider()
                    }
                    pausedAfterUtc = fix.timeUtc
                    return@collect
                }
                if (fix.provider == Provider.REPLAY) {
                    // A replayed NMEA log must never stand as the device's live location to other apps. Remove the test
                    // provider (as for a stale link) so they fall back to the real GPS, rather than dropping only this
                    // fix and leaving the last real receiver position frozen as the device location for the whole replay.
                    if (providerAdded) {
                        DiagnosticsLogger.i(DIAG, "Mock location paused: replay fix, test provider removed")
                        teardownProvider()
                    }
                    pausedAfterUtc = fix.timeUtc
                    return@collect
                }
                pausedAfterUtc?.let { pausedAt ->
                    // The switchboard clears fixStale just before the next fix; the frozen fix it is
                    // combined with then must not be republished (teardown reset the duplicate check).
                    if (!fix.timeUtc.isAfter(pausedAt)) return@collect
                    pausedAfterUtc = null
                    DiagnosticsLogger.i(DIAG, "Mock location resumed: live fix from the receiver")
                }
                val drop = when {
                    // REPLAY is handled above (test provider torn down); it never reaches here.
                    !isExternalFix(fix) -> "internal fix"
                    isStale(fix)        -> "stale (late vs stream)"
                    !isValid(fix)       -> "invalid coords"
                    isDuplicate(fix)    -> null   // normal (same epoch re-delivered); not worth logging
                    else -> ""
                }
                debugCountMock(drop)
                if (drop != "") return@collect
                val poleTip = isExternalFix(fix) && heightsMayBePoleTip()
                DiagnosticsLogger.logOnChange(DIAG, "mock.poleTipAltitude", poleTip) {
                    if (poleTip) "Mock location altitude withheld: receiver positions are (or may be) the tilt-compensated pole tip"
                    else "Mock location altitude published: receiver positions are the antenna"
                }
                val heightInvalid = VerticalAccuracyValidity.isInvalid(fix)
                DiagnosticsLogger.logOnChange(DIAG, "mock.heightInvalid", heightInvalid) {
                    if (heightInvalid) "Mock location altitude withheld: receiver vertical accuracy is an invalid marker"
                    else "Mock location receiver vertical accuracy usable"
                }
                publishLocation(fix, fixToLocation(fix, antennaAboveCameraM, omitAltitude = poleTip))
            }
        }
    }

    // Debug-build accounting: what happened to the fixes reaching the publisher (see GnssDebugLog).
    private var debugPublished = 0
    private val debugDropped = mutableMapOf<String, Int>()

    /** [drop] = "" published, null duplicate (ignored), else the drop reason. */
    private fun debugCountMock(drop: String?) {
        if (!app.surrealar.gnss.debug.GnssDebugLog.enabled || drop == null) return
        if (drop.isEmpty()) debugPublished++ else debugDropped[drop] = (debugDropped[drop] ?: 0) + 1
        app.surrealar.gnss.debug.GnssDebugLog.every("mock.summary", "mock") {
            val line = "published=$debugPublished dropped=$debugDropped arActive=${arSessionActive.value} provider=$providerAdded"
            debugPublished = 0; debugDropped.clear()
            line
        }
    }

    /** Stop publishing and clean up the Android test provider. */
    fun stop() {
        publishJob?.cancel()
        publishJob = null
        teardownProvider()
    }

    // ── Predicates ────────────────────────────────────────────────────────────

    internal fun isExternalFix(fix: Fix): Boolean = fix.provider != Provider.INTERNAL

    /**
     * Skew-tolerant staleness (see [FixFreshnessGate]): a fix is stale when it arrives more than
     * [MAX_FIX_AGE_MS] later than the stream's normal delivery delay, or its GNSS time goes backwards.
     * The tablet clock vs GNSS time no longer matters — a skewed tablet clock previously made EVERY
     * fix "stale", so nothing was published (and AR silently ignored the external receiver).
     * After [STALE_RESET_COUNT] consecutive rejections the baseline is rebuilt, so a tablet clock
     * that jumps mid-session (network time sync) cannot block publishing permanently.
     */
    internal fun isStale(fix: Fix): Boolean {
        if (freshness.isFresh(fix)) {
            consecutiveStale = 0
            return false
        }
        if (++consecutiveStale >= STALE_RESET_COUNT) {
            DiagnosticsLogger.w("GNSS", "Mock location timing baseline reset: possible clock change staleFixes=$consecutiveStale")
            resetFreshness()
        }
        return true
    }

    private var freshness = FixFreshnessGate(MAX_FIX_AGE_MS)
    private var consecutiveStale = 0

    private fun resetFreshness() {
        freshness = FixFreshnessGate(MAX_FIX_AGE_MS)
        consecutiveStale = 0
    }

    internal fun isValid(fix: Fix): Boolean =
        fix.latDeg in -90.0..90.0 && fix.lonDeg in -180.0..180.0

    internal fun isDuplicate(fix: Fix): Boolean {
        // A fix far BEHIND the last published one is a time jump, not a duplicate: e.g. the first fix
        // after connect was dated from a wrong tablet date (no RMC/ZDA yet) a day ahead. Without this,
        // every later fix would be dropped as a "duplicate" for the rest of the session.
        if (fix.timeUtc.isBefore(lastPublishedUtc.minusSeconds(TIME_JUMP_RESET_SEC))) {
            DiagnosticsLogger.w(DIAG, "Mock location duplicate check reset: fix time jumped back lastPublishedUtc=$lastPublishedUtc")
            lastPublishedUtc = fix.timeUtc
            return false
        }
        if (!fix.timeUtc.isAfter(lastPublishedUtc)) return true
        lastPublishedUtc = fix.timeUtc
        return false
    }

    // ── Location conversion ───────────────────────────────────────────────────

    /**
     * Converts a GNSS [Fix] to an Android [Location] stamped with [LocationManager.GPS_PROVIDER].
     * All optional Fix fields (altitude, accuracy, speed, course) are set when present.
     */
    internal fun fixToLocation(
        fix: Fix,
        /** Antenna phase centre above the tablet camera (m): the injected height is the CAMERA's. */
        antennaAboveCameraM: Double = 0.0,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedNanos: Long = SystemClock.elapsedRealtimeNanos(),
        /** Leave the altitude out (receiver pole-tip positions: the antenna-to-camera offset does not apply). */
        omitAltitude: Boolean = false,
    ): Location =
        Location(LocationManager.GPS_PROVIDER).apply {
            latitude  = fix.latDeg
            longitude = fix.lonDeg

            // Android Location.altitude is WGS84 ellipsoidal (what ARCore expects). The fix is the
            // antenna; ARCore treats the location as the device, so lower it to the camera.
            // An epoch whose vertical accuracy is an invalid marker (e.g. Emlid 999 m: receiver height
            // corrections interrupted) has no usable height, so its altitude is withheld like a pole tip's.
            val heightUsable = !omitAltitude && !VerticalAccuracyValidity.isInvalid(fix)
            if (heightUsable) fix.altEllipsoidalM?.let { altitude = it - antennaAboveCameraM }
            fix.speedMps?.let       { speed = it.toFloat() }
            fix.courseDeg?.let      { bearing = it.toFloat() }

            // accuracy is mandatory — setTestProviderLocation throws if it is unset (0f). See
            // horizontalAccuracyFor: the receiver's own 68 % radius when it reports a usable one, else a
            // conservative ESTIMATE, flagged as such in the extras (Android has no provenance field).
            val h = horizontalAccuracyFor(fix)
            accuracy = h.meters
            extras = android.os.Bundle().apply { putString(EXTRA_ACCURACY_SOURCE, h.source) }

            // No altitude → no vertical accuracy either (a vertical accuracy without an altitude would
            // describe a height that is not there). Only a valid receiver value is passed on: never a
            // NaN / ≤ 0 / 999 m marker, and never an estimate.
            if (heightUsable && hasAltitude() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                fix.vAccM?.takeIf { VerticalAccuracyValidity.classify(it) == VerticalAccuracyStatus.VALID }
                    ?.let { verticalAccuracyMeters = it.toFloat() }
            }

            // time = the fix's GNSS epoch. elapsedRealtimeNanos is the monotonic clock fusion engines
            // (FLP/ARCore) use to align samples: back-date it by the fix's age so a fix that took
            // ~0.1–0.3 s to arrive isn't treated as current (≈0.2–0.4 m lag while walking). Only
            // plausible ages are trusted (device-clock skew must never move it into the future or far
            // past); otherwise arrival time is used, as before.
            val epochMs = fix.timeUtc.toEpochMilli()
            time = if (epochMs > 0L) epochMs else nowWallMs
            val ageMs = plausibleFixAgeMs(epochMs, nowWallMs)
            elapsedRealtimeNanos = nowElapsedNanos - (ageMs ?: 0L) * 1_000_000L
        }

    private val uere = io.github.pennstatecs.geokit.gnss.accuracy.UereTable()

    /** The horizontal accuracy put on a mock [Location] and where it came from ([ACCURACY_REPORTED] / [ACCURACY_ESTIMATED]). */
    internal data class HorizontalAccuracy(val meters: Float, val source: String) {
        val estimated: Boolean get() = source == ACCURACY_ESTIMATED
    }

    /** The receiver-reported horizontal accuracy (68 % radius, m) when usable: finite and > 0; else null. */
    internal fun reportedHorizontalAccuracyM(fix: Fix): Double? =
        fix.hAccM?.takeIf { it.isFinite() && it > 0.0 && it.toFloat().isFinite() && it.toFloat() > 0f }

    /**
     * Horizontal accuracy for the mock location (always finite and > 0, as Android requires).
     *
     * - Receiver reported a usable value → that value, source [ACCURACY_REPORTED].
     * - Otherwise an ESTIMATE, source [ACCURACY_ESTIMATED]: the app-wide DOP × UERE number when HDOP is known,
     *   but never smaller than the conservative per-status floor [fallbackHorizontalAccuracyM]; the floor alone
     *   when there is no HDOP. An RTK status without a receiver accuracy proves nothing about the actual error
     *   (wrong-fix ambiguity, base-coordinate error, multipath), so an estimate never claims cm-level accuracy:
     *   ARCore and other clients weight a location by this number, and an optimistic value would make them
     *   trust it more than the receiver itself vouched for.
     */
    internal fun horizontalAccuracyFor(fix: Fix): HorizontalAccuracy {
        reportedHorizontalAccuracyM(fix)?.let { return HorizontalAccuracy(it.toFloat(), ACCURACY_REPORTED) }
        val floor = fallbackHorizontalAccuracyM(fix.rtkStatus)
        // Strip the unusable receiver values so the estimator goes to DOP × UERE (it returns any present
        // hAcc/vAcc as-is, e.g. a NaN hAcc or a 999 m vAcc with no hAcc). Estimation input only.
        val dopEstimate = io.github.pennstatecs.geokit.gnss.accuracy.AccuracyEstimator
            .estimate(fix.copy(hAccM = null, vAccM = null), uere)
            .horizontalM?.toFloat()?.takeIf { it.isFinite() && it > 0f }
        return HorizontalAccuracy(maxOf(dopEstimate ?: floor, floor), ACCURACY_ESTIMATED)
    }

    /**
     * Conservative horizontal accuracy floor (m, ~68 %) for an ESTIMATE by solution type, used when the receiver
     * reports no usable accuracy. Deliberately pessimistic: RTK fixed 0.10 m (decimetre, not cm-level: the status
     * alone does not verify the fix), float 0.5 m, DGPS 1.5 m, anything else 5 m.
     */
    internal fun fallbackHorizontalAccuracyM(status: io.github.pennstatecs.geokit.gnss.model.RtkStatus): Float = when (status) {
        io.github.pennstatecs.geokit.gnss.model.RtkStatus.FIX   -> 0.10f
        io.github.pennstatecs.geokit.gnss.model.RtkStatus.FLOAT -> 0.5f
        io.github.pennstatecs.geokit.gnss.model.RtkStatus.DGPS  -> 1.5f
        else -> 5.0f
    }

    /** Fix age (ms) when it is plausible (0…[MAX_TRUSTED_FIX_AGE_MS]); null = don't back-date. */
    internal fun plausibleFixAgeMs(fixEpochMs: Long, nowWallMs: Long): Long? {
        if (fixEpochMs <= 0L) return null
        val age = nowWallMs - fixEpochMs
        return age.takeIf { it in 0L..MAX_TRUSTED_FIX_AGE_MS }
    }

    // ── Publishing ────────────────────────────────────────────────────────────

    private fun publishLocation(fix: Fix, location: Location) {
        val appRecvMs = System.currentTimeMillis()
        try {
            ensureProviderAdded()
            locationManager.setTestProviderLocation(LocationManager.GPS_PROVIDER, location)

            // Accuracy is a REQUIRED, non-zero field on the Android test provider, so when the source
            // fix carries no usable one we inject an estimate. Record the REAL source accuracy (null if
            // missing) plus this flag so a missing accuracy is never mistaken for a receiver-measured one.
            val hAccWasFallback = reportedHorizontalAccuracyM(fix) == null
            val fixTimeMs = fix.timeUtc.toEpochMilli()
            MockInjectionStatus.apply {
                providerActive = true
                injectionCount++
                lastInjectionAtMs = appRecvMs
                lastInjectedProvider = LocationManager.GPS_PROVIDER
                lastInjectedLat = location.latitude
                lastInjectedLon = location.longitude
                lastInjectedAltM = fix.altEllipsoidalM
                lastInjectedHAccM = fix.hAccM
                lastInjectedVAccM = fix.vAccM
                lastInjectedHAccWasFallback = hAccWasFallback
                lastSourceFixProvider = fix.provider.name
                lastSourceFixTimeMs = fixTimeMs
            }

            logInjection(fix, location, fixTimeMs, appRecvMs, hAccWasFallback)
            injectFailureLog.reset()
        } catch (e: SecurityException) {
            logInjectFailure("not_permitted", e) {
                "Mock location injection failed: app is not the selected mock location app"
            }
            MockInjectionStatus.providerActive = false
            _errorEvents.tryEmit(MockLocationError.NOT_PERMITTED)
        } catch (e: IllegalArgumentException) {
            logInjectFailure("provider_error", e) {
                "Mock location injection failed: test provider configuration error"
            }
            _errorEvents.tryEmit(MockLocationError.PROVIDER_ERROR)
        }
    }

    /**
     * Injection logging (fixes arrive at up to 10 Hz; the in-memory status updates every fix):
     * - I when the injected state (rtk, hAcc bucket, altitude set, reported/estimated accuracy) changes and
     *   holds [INJECT_STATE_HOLD_MS], plus a heartbeat every [INJECT_HEARTBEAT_MS];
     * - the full timing detail at D (debug builds only), at most every [INJECT_DETAIL_INTERVAL_MS].
     * Coordinates appear only in the debug-only GnssDebugLog trace; the DiagnosticsLogger lines carry
     * none (no lat/lon and no heights).
     */
    private fun logInjection(fix: Fix, location: Location, fixTimeMs: Long, appRecvMs: Long, hAccWasFallback: Boolean) {
        val hAcc = GnssFeedTracker.hAccBucket(fix.hAccM)
        val altitude = if (location.hasAltitude()) "set" else "none"
        val accuracy = if (hAccWasFallback) ACCURACY_ESTIMATED else ACCURACY_REPORTED
        val summary = { "MOCK_LOCATION_INJECTED rtk=${fix.rtkStatus} hAcc=$hAcc accuracy=$accuracy altitude=$altitude " +
            "sourceProvider=${fix.provider} injections=${MockInjectionStatus.injectionCount}" }
        DiagnosticsLogger.logOnChange(DIAG, "mock.inject.state", listOf(fix.rtkStatus, hAcc, altitude, accuracy),
            stableMs = INJECT_STATE_HOLD_MS, message = summary)
        DiagnosticsLogger.every(DIAG, "mock.inject.every", INJECT_HEARTBEAT_MS, message = summary)
        if (!DiagnosticsLogger.debugEnabled) return
        DiagnosticsLogger.every(DIAG, "mock.inject.detail", INJECT_DETAIL_INTERVAL_MS, level = 'D') {
            val backdatedMs = plausibleFixAgeMs(fixTimeMs, appRecvMs)
            app.surrealar.gnss.debug.GnssDebugLog.event("mock") {
                "injected lat=${"%.7f".format(location.latitude)} lon=${"%.7f".format(location.longitude)}"
            }
            "MOCK_LOCATION_INJECTED detail=true fixTimeMs=$fixTimeMs appRecvMs=$appRecvMs ageMs=${appRecvMs - fixTimeMs} " +
                "backdatedMs=${backdatedMs ?: "none"} altitude=$altitude " +
                "antennaAboveCameraM=${"%.2f".format(antennaAboveCameraM)} " +
                "hAccM=${fix.hAccM?.let { "%.2f".format(it) } ?: "unknown"}" +
                (if (hAccWasFallback) " estimatedAccM=${location.accuracy}" else "") +
                " vAccM=${fix.vAccM?.let { "%.2f".format(it) } ?: "unknown"} rtk=${fix.rtkStatus}"
        }
    }

    /*
     * These failures repeat on every fix while AR keeps publishing enabled. Log the first one with its
     * stack trace, then at most once per minute without it.
     */
    private val injectFailureLog = FailureLogThrottle(INJECT_FAILURE_LOG_INTERVAL_MS)

    private inline fun logInjectFailure(kind: String, e: Throwable, message: () -> String) {
        when (injectFailureLog.decide(kind)) {
            FailureLogThrottle.Mode.FULL -> DiagnosticsLogger.w(DIAG, message(), e)
            FailureLogThrottle.Mode.BRIEF ->
                DiagnosticsLogger.w(DIAG, message() + " (still failing, repeats suppressed for 60 s)")
            FailureLogThrottle.Mode.NONE -> Unit
        }
    }

    @SuppressLint("WrongConstant")
    private fun ensureProviderAdded() {
        if (providerAdded) return
        try {
            locationManager.addTestProvider(
                LocationManager.GPS_PROVIDER,
                /* requiresNetwork */   false,
                /* requiresSatellite */ false,
                /* requiresCell */      false,
                /* hasMonetaryCost */   false,
                /* supportsAltitude */  true,
                /* supportsSpeed */     true,
                /* supportsBearing */   true,
                /* powerRequirement */  Criteria.POWER_LOW,
                /* accuracy */          Criteria.ACCURACY_FINE
            )
            locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            providerAdded = true
            MockInjectionStatus.providerActive = true
            DiagnosticsLogger.i(DIAG, "MOCK_LOCATION_START provider=gps state=added")
        } catch (e: SecurityException) {
            // Propagated to caller, which handles it uniformly
            throw e
        } catch (e: IllegalArgumentException) {
            // Provider already registered by this process from a previous start; treat as added.
            providerAdded = true
            MockInjectionStatus.providerActive = true
            locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, true)
            DiagnosticsLogger.i(DIAG, "MOCK_LOCATION_START provider=gps state=reEnabled")
        }
    }

    /**
     * [providerAdded] lives only in memory. If the previous process died while the GPS test provider
     * was registered (killed in the background, crash), Android can keep GPS_PROVIDER mocked with no
     * one injecting — internal GNSS would then sit on "waiting" until reboot. Remove any leftover
     * provider once at start; it is re-added on demand if publishing is needed. Failures are expected
     * (no leftover → IllegalArgumentException; app not the mock-location app → SecurityException).
     */
    private fun removeLeftoverTestProvider() {
        try {
            locationManager.removeTestProvider(LocationManager.GPS_PROVIDER)
            DiagnosticsLogger.i(DIAG, "MOCK_LOCATION_CLEANUP provider=gps result=leftoverRemoved")
        } catch (_: IllegalArgumentException) {
            // No leftover provider — the normal case.
        } catch (_: SecurityException) {
            // Not selected as the mock location app: this app could not have left one behind.
        } catch (e: Exception) {
            DiagnosticsLogger.w(DIAG, "MOCK_LOCATION_CLEANUP provider=gps result=failed", e)
        }
        providerAdded = false
        MockInjectionStatus.providerActive = false
    }

    private fun teardownProvider() {
        if (!providerAdded) return
        try {
            locationManager.setTestProviderEnabled(LocationManager.GPS_PROVIDER, false)
            locationManager.removeTestProvider(LocationManager.GPS_PROVIDER)
            DiagnosticsLogger.i(DIAG, "MOCK_LOCATION_STOP provider=gps result=removed " +
                "injections=${MockInjectionStatus.injectionCount}")
        } catch (e: Exception) {
            DiagnosticsLogger.w(DIAG, "MOCK_LOCATION_STOP provider=gps result=failed", e)
        } finally {
            providerAdded = false
            MockInjectionStatus.providerActive = false
            resetFreshness()  // the next publishing session builds its own timing baseline
            lastPublishedUtc = Instant.EPOCH  // …and its own duplicate check
        }
    }

    // ── Error enum ────────────────────────────────────────────────────────────

    /** Why mock-location publishing failed; surfaced so the UI can guide the user to a fix. */
    enum class MockLocationError {
        /**
         * The app has not been selected as the mock location app in Developer Options.
         * Guide the user to: Settings → Developer Options → Select mock location app.
         */
        NOT_PERMITTED,

        /** The test provider could not be configured; see Logcat for details. */
        PROVIDER_ERROR
    }

    companion object {
        /** Location extras key: where the horizontal accuracy came from ([ACCURACY_REPORTED] / [ACCURACY_ESTIMATED]). */
        const val EXTRA_ACCURACY_SOURCE = "app.surrealar.accuracySource"
        /** The receiver reported the horizontal accuracy (68 % radius). */
        const val ACCURACY_REPORTED = "reported"
        /** No usable receiver accuracy: a conservative app estimate (never receiver-measured). */
        const val ACCURACY_ESTIMATED = "estimated"
        /** Diagnostic export tag for all mock-location lifecycle/injection events. */
        private const val DIAG = "GNSS"
        /** An injected state change (rtk / hAcc bucket / altitude / accuracy source) must hold this long to be logged. */
        private const val INJECT_STATE_HOLD_MS = 5_000L
        /** Injection heartbeat line while publishing, even when nothing changed. */
        private const val INJECT_HEARTBEAT_MS = 300_000L
        /** Debug-build detail line spacing (timing, accuracy values). */
        private const val INJECT_DETAIL_INTERVAL_MS = 60_000L
        /** Repeated injection failures are logged at most this often after the first. */
        private const val INJECT_FAILURE_LOG_INTERVAL_MS = 60_000L
        /** Fix ages beyond this (or negative = device clock ahead) are treated as clock skew, not latency. */
        internal const val MAX_TRUSTED_FIX_AGE_MS = 1_000L

        /** Drop fixes delivered more than 10 seconds later than the stream's normal delay. */
        internal const val MAX_FIX_AGE_MS = 10_000L

        /** Consecutive stale fixes after which the timing baseline is rebuilt (clock jump recovery). */
        internal const val STALE_RESET_COUNT = 5

        /** A fix this far (s) behind the last published one resets the duplicate check (time jump). */
        internal const val TIME_JUMP_RESET_SEC = 60L
    }
}
