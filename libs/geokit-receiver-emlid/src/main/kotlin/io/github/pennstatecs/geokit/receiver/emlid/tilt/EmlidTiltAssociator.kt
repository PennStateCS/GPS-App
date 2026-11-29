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

    private val lock = Any()
    private val wake = MutableStateFlow(0L)
    private var revision = 0L
    private var connectionGeneration: Long? = null
    private var resetAtMs: Long? = null

    /** The newest ETC reading (live or stale), null when none since the last [reset]. */
    public fun latestReading(): EmlidTiltReading? = synchronized(lock) { tracker.latestReading() }

    /** True while ETC keeps arriving. */
    public fun isStreamLive(nowMs: Long = clockMs()): Boolean = synchronized(lock) { tracker.isEtcStreamLive(nowMs) }

    /** Selects the reader generation before its first line; old fixes and lines are no longer eligible. */
    public fun beginConnection(generation: Long): Unit = synchronized(lock) {
        connectionGeneration = generation
        resetAtMs = null
        clearLocked()
    }

    /** Whether a fix belongs to the active reader and has not been invalidated by a reset. */
    public fun isCurrent(fix: Fix): Boolean = synchronized(lock) { currentLocked(fix) }

    /**
     * Evidence revision: advances on every [reset] and [beginConnection]. Read it **before** classifying a fix and
     * pass it to [runIfCurrent], so an interpretation made under settings that a reset has since replaced is never
     * acted on.
     */
    public val evidenceRevision: Long get() = synchronized(lock) { revision }

    /**
     * Runs [block] while holding the associator's lock — the same lock [reset] and [beginConnection] take — only if
     * [fix] is still current and the evidence [evidenceRevision] still equals [expectedRevision]; returns its result, or false
     * without running it. Because a reset cannot interleave, an action such as committing a capture admission and
     * averaging the fix is atomic with respect to connection and profile changes. [block] must be short and must not
     * call back into this associator from another thread.
     */
    public fun runIfCurrent(fix: Fix, expectedRevision: Long, block: () -> Boolean): Boolean = synchronized(lock) {
        if (revision != expectedRevision || !currentLocked(fix)) false else block()
    }

    private fun currentLocked(fix: Fix): Boolean {
        val p = fix.provenance
        if (connectionGeneration != p?.connectionGeneration) return false
        val cutoff = resetAtMs
        return cutoff == null || (p?.arrivalMonotonicMs?.let { it > cutoff } == true)
    }

    /** Untagged input is supported only before a host selects an explicit reader generation. */
    public fun onSentence(sentence: NmeaSentence): Boolean = synchronized(lock) {
        if (connectionGeneration != null) false else insertLocked(sentence)
    }

    /** Inserts a line only if it came from the current TCP reader. */
    public fun onSentence(sentence: NmeaSentence, generation: Long): Boolean = synchronized(lock) {
        if (connectionGeneration != generation) false else insertLocked(sentence)
    }

    private fun insertLocked(sentence: NmeaSentence): Boolean {
        val accepted = tracker.onSentence(sentence, clockMs())
        if (accepted) wake.value = wake.value + 1
        return accepted
    }

    /** The association of [fix] without waiting (as of now). */
    public fun associateNow(fix: Fix, arrivalMs: Long = arrivalOf(fix)): EmlidTiltAssociation = synchronized(lock) {
        if (!currentLocked(fix)) unmatched() else tracker.associate(timeOfDaySeconds(fix), arrivalMs)
    }

    /** Waits only within the arrival deadline and never crosses a reset or connection generation. */
    public suspend fun associate(fix: Fix, arrivalMs: Long = arrivalOf(fix)): EmlidTiltAssociation {
        val tod = timeOfDaySeconds(fix)
        val (rev, initial) = synchronized(lock) {
            if (!currentLocked(fix)) return unmatched()
            revision to tracker.associate(tod, arrivalMs)
        }
        var a = initial
        if (a.match == TiltMatch.NOT_MATCHED && etcWaitMs > 0) {
            val remaining = arrivalMs + etcWaitMs - clockMs()
            if (remaining > 0) withTimeoutOrNull(remaining) {
                wake.first {
                    synchronized(lock) {
                        if (revision != rev || !currentLocked(fix)) true
                        else {
                            a = tracker.associate(tod, arrivalMs)
                            a.match != TiltMatch.NOT_MATCHED
                        }
                    }
                }
            }
        }
        return synchronized(lock) {
            if (revision != rev || !currentLocked(fix)) unmatched() else a
        }
    }

    /** Clears evidence; tagged fixes already received in this connection are invalidated. */
    public fun reset(): Unit = synchronized(lock) {
        resetAtMs = if (connectionGeneration != null) clockMs() else null
        clearLocked()
    }

    private fun clearLocked() {
        revision++
        tracker.reset()
        wake.value = wake.value + 1
    }

    private fun unmatched() = EmlidTiltAssociation.unknown(TiltMatch.NOT_MATCHED)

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
