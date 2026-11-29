package io.github.pennstatecs.geokit.receiver.emlid.tilt

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import io.github.pennstatecs.geokit.gnss.model.withArrival
import io.github.pennstatecs.geokit.receiver.emlid.nmea.ETC
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Asynchronous ETC ↔ fix association (arrival-based deadline, reset generations), deterministic clock. */
@OptIn(ExperimentalCoroutinesApi::class)
class EmlidTiltAssociatorTest {
    private var now = 1_000_000L
    private val day0 = Instant.parse("2026-11-28T00:00:00Z").toEpochMilli()

    private fun comp(time: String) = ETC("GN", time, "30,00,123.4,1.2,2.344,0.01,0.01,0.02".split(","))
    /** A fix at hh:mm:ss.cc that arrived at [arrivalMs]. */
    private fun fix(hhmmss: String, arrivalMs: Long, source: TimestampSource = TimestampSource.NMEA_ZDA): Fix {
        val h = hhmmss.substring(0, 2).toInt(); val m = hhmmss.substring(2, 4).toInt(); val s = hhmmss.substring(4).toDouble()
        val ms = day0 + ((h * 3600 + m * 60) * 1000L) + Math.round(s * 1000)
        return Fix(provider = Provider.EXTERNAL_TCP, timeUtc = Instant.ofEpochMilli(ms), timestampSource = source,
            latDeg = 41.0, lonDeg = -76.0, altEllipsoidalM = 100.0, altMslM = null, geoidSeparationM = null,
            hDop = 0.8, vDop = 1.0, pDop = 1.2, hAccM = 0.02, vAccM = 0.03, stdDevEastM = null, stdDevNorthM = null, stdDevUpM = null,
            rtkStatus = RtkStatus.FIX, satsUsed = 20, satsVisible = 25, diffAgeS = 1.0, speedMps = 0.0, courseDeg = 0.0,
        ).withArrival(arrivalMs)
    }
    private fun associator() = EmlidTiltAssociator(clockMs = { now }, etcWaitMs = 1_000)

    @Test fun `ETC before the fix matches at once`() = runTest {
        val a = associator()
        a.onSentence(comp("170000.00"))
        assertEquals(TiltMatch.MATCHED, a.associate(fix("170000.00", now)).match)
    }

    @Test fun `ETC after the fix is awaited, within the arrival deadline`() = runTest {
        val a = associator()
        a.onSentence(comp("165959.80"))                 // stream live
        val pending = async { a.associate(fix("170000.00", now)) }
        runCurrent(); assertFalse(pending.isCompleted)
        now += 50; a.onSentence(comp("170000.00")); runCurrent()
        assertEquals(TiltMatch.MATCHED, pending.await().match)
    }

    @Test fun `a fix processed late never restarts the wait`() = runTest {
        val a = associator()
        a.onSentence(comp("165959.80"))
        val arrived = now
        now += 1_500                                    // processed 1.5 s after arrival: deadline already passed
        val result = async { a.associate(fix("170000.00", arrived)) }
        runCurrent()
        assertTrue("no new wait window", result.isCompleted)
        assertEquals(TiltMatch.NOT_MATCHED, result.await().match)
    }

    @Test fun `a missing ETC times out at the deadline`() = runTest {
        val a = associator()
        a.onSentence(comp("165959.80"))
        val pending = async { a.associate(fix("170000.00", now)) }
        advanceTimeBy(999); runCurrent(); assertFalse(pending.isCompleted)
        advanceTimeBy(2); runCurrent()
        assertEquals(TiltMatch.NOT_MATCHED, pending.await().match)
    }

    @Test fun `a reset during the wait ends unmatched, and the new connection's ETC is not paired`() = runTest {
        val a = associator()
        a.onSentence(comp("165959.80"))
        val pending = async { a.associate(fix("170000.00", now)) }
        runCurrent()
        a.reset()
        a.onSentence(comp("170000.00"))                // arrives on the new connection
        runCurrent()
        assertEquals(TiltMatch.NOT_MATCHED, pending.await().match)
        assertNull("reset forgot the old readings", associator().latestReading())
    }

    @Test fun `several pending fixes each get their own ETC`() = runTest {
        val a = associator()
        a.onSentence(comp("165959.80"))
        val p1 = async { a.associate(fix("170000.00", now)) }
        val p2 = async { a.associate(fix("170000.20", now)) }
        runCurrent()
        now += 10; a.onSentence(comp("170000.20")); runCurrent()
        now += 10; a.onSentence(comp("170000.00")); runCurrent()
        assertEquals(TiltMatch.MATCHED, p1.await().match)
        assertEquals(TiltMatch.MATCHED, p2.await().match)
    }

    @Test fun `unknown timestamps are never matched by chance`() = runTest {
        val a = associator()
        a.onSentence(comp("170000.00"))
        assertEquals(TiltMatch.NO_FIX_TIME, a.associate(fix("170000.00", now, TimestampSource.UNKNOWN)).match)
        assertNull(EmlidTiltAssociator.timeOfDaySeconds(fix("170000.00", now, TimestampSource.UNKNOWN)))
    }

    @Test fun `midnight rollover keeps the time of day`() {
        assertEquals(0.0, EmlidTiltAssociator.timeOfDaySeconds(fix("000000.00", now))!!, 0.0)
        assertEquals(86_399.9, EmlidTiltAssociator.timeOfDaySeconds(fix("235959.90", now))!!, 1e-9)
    }

    private fun tagged(generation: Long, time: String = "170000.00"): Fix {
        val f = fix(time, now)
        return f.copy(provenance = f.provenance!!.copy(connectionGeneration = generation))
    }

    @Test fun `buffered fixes cannot match ETC from a later connection`() = runTest {
        val a = associator()
        a.beginConnection(1)
        val old = tagged(1)
        a.beginConnection(2)
        assertFalse(a.onSentence(comp("170000.00"), 1))
        assertTrue(a.onSentence(comp("170000.00"), 2))
        assertEquals(TiltMatch.NOT_MATCHED, a.associate(old).match)
        assertEquals(TiltMatch.NOT_MATCHED, a.associateNow(old).match)
        assertFalse(a.isCurrent(old))
        assertEquals(TiltMatch.MATCHED, a.associate(tagged(2)).match)
        assertFalse(a.isCurrent(fix("170000.00", now)))
    }

    @Test fun `generation change wakes pending associations and rejects old lines`() = runTest {
        val a = associator()
        a.beginConnection(1)
        a.onSentence(comp("165959.80"), 1)
        val p = async { a.associate(tagged(1)) }
        runCurrent()
        assertFalse(p.isCompleted)
        a.beginConnection(2)
        assertFalse(a.onSentence(comp("170000.00"), 1))
        a.onSentence(comp("170000.00"), 2)
        runCurrent()
        assertEquals(TiltMatch.NOT_MATCHED, p.await().match)
        assertEquals(TiltMatch.MATCHED, a.associateNow(tagged(2)).match)
    }

    @Test fun `profile reset invalidates already received fixes in the same connection`() = runTest {
        val a = associator()
        a.beginConnection(4)
        val old = tagged(4)
        a.reset()
        now++
        a.onSentence(comp("170000.00"), 4)
        assertEquals(TiltMatch.NOT_MATCHED, a.associateNow(old).match)
        assertEquals(TiltMatch.MATCHED, a.associateNow(tagged(4)).match)
    }

    // ------------------------------------------------------------------ 2026-11-29: generation-bound admission

    private fun tagged(hhmmss: String, arrivalMs: Long, generation: Long): Fix = fix(hhmmss, arrivalMs).let {
        it.copy(provenance = it.provenance!!.copy(connectionGeneration = generation))
    }

    @Test fun `runIfCurrent runs only for a current fix under an unchanged revision`() {
        val a = associator(); a.beginConnection(3)
        val f = tagged("170000.00", now, 3)
        val rev = a.evidenceRevision
        assertTrue(a.runIfCurrent(f, rev) { true })
        assertFalse("block result is returned", a.runIfCurrent(f, rev) { false })
        a.reset()                                                     // profile / settings reset
        var ran = false
        assertFalse(a.runIfCurrent(f, rev) { ran = true; true })
        assertFalse("never runs after the revision changed", ran)
        assertFalse("an old-generation fix is never current", a.runIfCurrent(tagged("170001.00", now + 10, 2), a.evidenceRevision) { true })
        assertFalse("untagged evidence cannot enter a tagged connection", a.runIfCurrent(fix("170001.00", now + 10), a.evidenceRevision) { true })
    }

    /** A GGA RECEIVED before a reset but released after it (GST hold) carries its original arrival, so the reset cutoff
     * rejects it; with publication-time stamping it used to be treated as current. */
    @Test fun `a fix received before a reset is not current even if it is processed after`() {
        val a = associator(); a.beginConnection(1)
        val received = now
        now += 200; a.reset()                                         // reset while the GGA is held
        now += 150
        assertFalse(a.isCurrent(tagged("170000.00", received, 1)))
        assertTrue(a.isCurrent(tagged("170000.20", now, 1)))           // a fix that arrived after the reset is
    }

    @Test fun `identical UTC times from two connections never match across them`() = runTest {
        val a = associator(); a.beginConnection(1)
        a.onSentence(comp("170000.00"), 1)
        a.beginConnection(2)
        assertFalse("old connection's ETC is gone", a.onSentence(comp("170000.00"), 1))
        val r = a.associateNow(tagged("170000.00", now, 2))
        assertEquals(TiltMatch.NO_ETC_SEEN, r.match)
        assertEquals(TiltMatch.NOT_MATCHED, a.associateNow(tagged("170000.00", now, 1)).match)
    }

    @Test fun `a pending association does not survive a connection replacement or a reset`() = runTest {
        val a = associator(); a.beginConnection(1)
        a.onSentence(comp("165959.80"), 1)
        val p1 = async { a.associate(tagged("170000.00", now, 1)) }
        runCurrent(); a.beginConnection(2); a.onSentence(comp("170000.00"), 2); runCurrent()
        assertEquals(TiltMatch.NOT_MATCHED, p1.await().match)
        a.onSentence(comp("170000.80"), 2)
        val p2 = async { a.associate(tagged("170001.00", now, 2)) }
        runCurrent(); a.reset(); a.onSentence(comp("170001.00"), 2); runCurrent()
        assertEquals(TiltMatch.NOT_MATCHED, p2.await().match)
    }
}

