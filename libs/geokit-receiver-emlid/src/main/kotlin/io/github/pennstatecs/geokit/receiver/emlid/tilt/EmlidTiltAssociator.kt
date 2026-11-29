package io.github.pennstatecs.geokit.receiver.emlid.tilt

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import io.github.pennstatecs.geokit.gnss.nmea.sentence.NmeaSentence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asynchronous ETC ↔ fix association for a live Emlid stream, on top of [EmlidTiltTracker] (whose matching rules are
 * unchanged). An RS4 sends an epoch's ETC *after* its GGA, so a fix processed before its ETC arrived waits for it —
 * but only until [etcWaitMs] after the fix's **arrival** (its [io.github.pennstatecs.geokit.gnss.model.FixProvenance]
 * arrival time), never after its processing time: a fix processed late never waits beyond that, and a dropped ETC costs
 * at most one wait. An older ETC is never paired.
 *
 * [reset] (connection, source or profile change) forgets every ETC and starts a new generation: an association pending
 * across a reset returns [TiltMatch.NOT_MATCHED] rather than pairing an ETC of the new connection with a fix of the old.
 *
 * Thread-safety: [onSentence] may run on the reader thread while [associate] suspends in another coroutine; both are
 * safe concurrently (the tracker is synchronised; waiters re-check the tracker on every ETC, so a conflated wake-up
 * cannot be missed). Time is the caller's monotonic [clockMs], the same clock that stamped the fixes' arrival.
 *
 * @param clockMs host monotonic clock (ms).
 * @param etcWaitMs how long after a fix's arrival its ETC may still arrive; 0 = never wait.
 */
public class EmlidTiltAssociator(
    private val clockMs: () -> Long,
    private val etcWaitMs: Long,
    private val tracker: EmlidTiltTracker = EmlidTiltTracker(),
) {
    init { require(etcWaitMs >= 0) { "etcWaitMs must be >= 0" } }

    /** Bumped per accepted ETC and per reset: wakes waiting associations. */
    private val wake = MutableStateFlow(0L)
    @Volatile private var generation = 0L

    /** The newest ETC reading (live or stale), null when none since the last [reset]. */
    public fun latestReading(): EmlidTiltReading? = tracker.latestReading()

    /** True while ETC keeps arriving (see [EmlidTiltTracker.isEtcStreamLive]). */
    public fun isStreamLive(nowMs: Long = clockMs()): Boolean = tracker.isEtcStreamLive(nowMs)

    /** Feeds one parsed sentence received now; returns true when it was an ETC the tracker accepted. */
    public fun onSentence(sentence: NmeaSentence): Boolean {
        val accepted = tracker.onSentence(sentence, clockMs())
        if (accepted) wake.value = wake.value + 1
        return accepted
    }

    /** The association of [fix] without waiting (as of now). */
    public fun associateNow(fix: Fix, arrivalMs: Long = arrivalOf(fix)): EmlidTiltAssociation =
        tracker.associate(timeOfDaySeconds(fix), arrivalMs)

    /**
     * The association of [fix], waiting for its ETC until at most [arrivalMs] + [etcWaitMs] (arrival defaults to the
     * fix's recorded arrival, else now). Cancellation propagates.
     */
    public suspend fun associate(fix: Fix, arrivalMs: Long = arrivalOf(fix)): EmlidTiltAssociation {
        val gen = generation
        val tod = timeOfDaySeconds(fix)
        var a = tracker.associate(tod, arrivalMs)
        if (a.match == TiltMatch.NOT_MATCHED && etcWaitMs > 0) {
            val remaining = arrivalMs + etcWaitMs - clockMs()
            if (remaining > 0) withTimeoutOrNull(remaining) {
                wake.first {
                    if (generation != gen) return@first true
                    a = tracker.associate(tod, arrivalMs)
                    a.match != TiltMatch.NOT_MATCHED
                }
            }
        }
        return if (generation != gen) EmlidTiltAssociation.unknown(TiltMatch.NOT_MATCHED) else a
    }

    /** Forgets every ETC and starts a new generation (pending associations end unmatched). */
    public fun reset() {
        generation++
        tracker.reset()
        wake.value = wake.value + 1
    }

    private fun arrivalOf(fix: Fix): Long = fix.provenance?.arrivalMonotonicMs ?: clockMs()

    public companion object {
        private const val DAY_MS = 86_400_000L

        /**
         * UTC time of day (s) of [fix] for ETC matching; null when the time is not a GNSS time of day (unknown source,
         * or a device-clock time that is not on a receiver epoch).
         */
        public fun timeOfDaySeconds(fix: Fix): Double? {
            val ms = fix.timeUtc.toEpochMilli()
            if (fix.timestampSource == TimestampSource.DEVICE && Math.floorMod(ms, 10L) != 0L) return null
            if (fix.timestampSource == TimestampSource.UNKNOWN) return null
            return Math.floorMod(ms, DAY_MS) / 1000.0
        }
    }
}
