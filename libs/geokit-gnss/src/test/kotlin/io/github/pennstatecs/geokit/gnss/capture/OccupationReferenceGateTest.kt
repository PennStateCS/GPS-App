package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate.Decision
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate.StopReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mixed-reference prevention, receiver-neutral (no vendor types). */
class OccupationReferenceGateTest {

    private fun ev(r: EpochReference, matched: Boolean = false, stale: Boolean = false, fw: Boolean = false, warn: Boolean = false) =
        ReferenceEvidence(r, tiltMatched = matched, tiltStreamStale = stale, firmwareUnconfirmed = fw, receiverWarning = warn)
    private fun gate() = OccupationReferenceGate(noValidEpochsMs = 10_000)

    @Test fun `not applicable epochs are admitted and bind the antenna group`() {
        val g = gate()
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.NOT_APPLICABLE), 5, 0))
        assertEquals(EpochReference.ANTENNA, g.bound)
        assertNull(gate().bound)
    }

    @Test fun `antenna and pole tip are never averaged together`() {
        val g = gate()
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.ANTENNA_UNCERTAIN), 0, 0))
        assertEquals(EpochReference.ANTENNA, g.bound)
        val stop = g.decide(ev(EpochReference.POLE_TIP, matched = true), averaged = 3, nowMs = 1)
        assertEquals(StopReason.REFERENCE_CHANGED, (stop as Decision.Stop).reason)
        assertEquals("antenna → pole tip", stop.detail)
    }

    @Test fun `before anything is averaged the occupation rebinds`() {
        val g = gate()
        g.decide(ev(EpochReference.ANTENNA), 0, 0)
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 1))
        assertEquals(EpochReference.POLE_TIP, g.bound)
    }

    @Test fun `pole tip with a receiver warning is excluded`() {
        val g = gate()
        assertTrue(g.decide(ev(EpochReference.POLE_TIP, matched = true, warn = true), 0, 0) is Decision.Exclude)
        assertEquals(1, g.excluded)
    }

    @Test fun `pole-tip occupation stops on lost tilt, stale stream or unconfirmed firmware, excludes a single unmatched epoch`() {
        fun poleTip() = gate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals(StopReason.TILT_LOST, (poleTip().decide(ev(EpochReference.MAY_BE_COMPENSATED, matched = true), 2, 1) as Decision.Stop).reason)
        assertEquals(StopReason.TILT_LOST, (poleTip().decide(ev(EpochReference.MAY_BE_COMPENSATED, stale = true), 2, 1) as Decision.Stop).reason)
        assertEquals(StopReason.FIRMWARE_UNKNOWN, (poleTip().decide(ev(EpochReference.MAY_BE_COMPENSATED, fw = true, matched = true), 2, 1) as Decision.Stop).reason)
        assertTrue(poleTip().decide(ev(EpochReference.MAY_BE_COMPENSATED), 2, 1) is Decision.Exclude)
    }

    @Test fun `antenna occupation stops when a matched tilt state makes it possibly compensated`() {
        val g = gate().also { it.decide(ev(EpochReference.ANTENNA), 0, 0) }
        assertTrue(g.decide(ev(EpochReference.MAY_BE_COMPENSATED), 2, 1) is Decision.Exclude)
        assertEquals(StopReason.REFERENCE_CHANGED, (g.decide(ev(EpochReference.MAY_BE_COMPENSATED, matched = true), 2, 2) as Decision.Stop).reason)
    }

    @Test fun `possibly compensated epochs with nothing admitted stop after the timeout`() {
        val g = gate()
        assertTrue(g.decide(ev(EpochReference.MAY_BE_COMPENSATED), 0, 0) is Decision.Exclude)
        assertTrue(g.decide(ev(EpochReference.MAY_BE_COMPENSATED), 0, 9_999) is Decision.Exclude)
        assertEquals(StopReason.MAY_BE_COMPENSATED, (g.decide(ev(EpochReference.MAY_BE_COMPENSATED), 0, 10_000) as Decision.Stop).reason)
        // An admissible epoch resets the timer.
        val h = gate()
        h.decide(ev(EpochReference.MAY_BE_COMPENSATED), 0, 0)
        h.decide(ev(EpochReference.ANTENNA), 0, 5_000)
        assertTrue(h.decide(ev(EpochReference.MAY_BE_COMPENSATED), 0, 12_000) is Decision.Exclude)
    }

    // ── Suspension and interruption (2026-11-28) ────────────────────────────────────────────────────

    private fun lossGate() = OccupationReferenceGate(noValidEpochsMs = 10_000, referenceLossMs = 5_000)
    private val unmatched = ev(EpochReference.MAY_BE_COMPENSATED)

    @Test fun `a single unmatched epoch during a pole-tip occupation is excluded and recovery resets the grace period`() {
        val g = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertTrue(g.decide(unmatched, 5, 1_000) is Decision.Exclude)
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.POLE_TIP, matched = true), 5, 1_200))
        // Intermittent: each gap shorter than the grace period, never a stop.
        for (t in listOf(2_000L, 6_500L, 6_600L)) assertTrue(g.decide(unmatched, 6, t) is Decision.Exclude)
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.POLE_TIP, matched = true), 6, 6_700))
    }

    @Test fun `persistent unmatched evidence during capture interrupts after the grace period`() {
        val g = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertTrue(g.decide(unmatched, 5, 1_000) is Decision.Exclude)
        assertTrue(g.decide(unmatched, 5, 5_999) is Decision.Exclude)
        val stop = g.decide(unmatched, 5, 6_000) as Decision.Stop
        assertEquals(StopReason.REFERENCE_UNCERTAIN, stop.reason)
    }

    @Test fun `persistent unmatched evidence in an antenna occupation also interrupts`() {
        val g = lossGate().also { it.decide(ev(EpochReference.ANTENNA), 0, 0) }
        assertTrue(g.decide(unmatched, 3, 0) is Decision.Exclude)
        assertEquals(StopReason.REFERENCE_UNCERTAIN, (g.decide(unmatched, 3, 5_000) as Decision.Stop).reason)
    }

    @Test fun `persistent receiver warnings interrupt, before and during capture`() {
        val warn = ev(EpochReference.POLE_TIP, matched = true, warn = true)
        val before = lossGate()
        assertTrue(before.decide(warn, 0, 0) is Decision.Exclude)
        assertEquals(StopReason.RECEIVER_WARNING, (before.decide(warn, 0, 5_000) as Decision.Stop).reason)
        val during = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertTrue(during.decide(warn, 4, 100) is Decision.Exclude)
        assertEquals(StopReason.RECEIVER_WARNING, (during.decide(warn, 4, 5_100) as Decision.Stop).reason)
    }

    @Test fun `confirmed tilt loss and firmware doubt still stop at once`() {
        val g = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals(StopReason.TILT_LOST, (g.decide(ev(EpochReference.MAY_BE_COMPENSATED, matched = true), 2, 1) as Decision.Stop).reason)
        val h = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals(StopReason.FIRMWARE_UNKNOWN, (h.decide(ev(EpochReference.MAY_BE_COMPENSATED, fw = true), 2, 1) as Decision.Stop).reason)
    }

    @Test fun `not applicable evidence after a pole-tip binding stops, after an antenna binding is compatible`() {
        val before = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals("before averaging: rebinds to antenna", Decision.Accept, before.decide(ev(EpochReference.NOT_APPLICABLE), 0, 1))
        assertEquals(EpochReference.ANTENNA, before.bound)
        val pole = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals(StopReason.REFERENCE_CHANGED, (pole.decide(ev(EpochReference.NOT_APPLICABLE), 3, 2) as Decision.Stop).reason)
        val ant = lossGate().also { it.decide(ev(EpochReference.ANTENNA), 0, 0) }
        assertEquals(Decision.Accept, ant.decide(ev(EpochReference.NOT_APPLICABLE), 3, 1))
    }

    @Test fun `provenance comes only from committed (averaged) epochs`() {
        val g = lossGate()
        val uncertain = ev(EpochReference.ANTENNA_UNCERTAIN)
        assertEquals(Decision.Accept, g.decide(uncertain, 0, 0))
        assertEquals("accepted by the gate but rejected later: not uncertain", false, g.uncertainAveraged)
        val confirmed = ev(EpochReference.ANTENNA, matched = true)
        g.decide(confirmed, 0, 1); assertTrue(g.commit(g.lastAdmission!!))
        assertEquals(false, g.uncertainAveraged)
        assertEquals(mapOf(EpochReference.ANTENNA to 1), g.averagedByReference)
        g.decide(uncertain, 1, 2); assertTrue(g.commit(g.lastAdmission!!))
        assertEquals(true, g.uncertainAveraged)
    }

    // ── Final integrity pass (2026-11-28) ──────────────────────────────────────────────────────────

    private val na = ev(EpochReference.NOT_APPLICABLE)
    private val pole = ev(EpochReference.POLE_TIP, matched = true)
    private val antenna = ev(EpochReference.ANTENNA, matched = true)

    @Test fun `NOT_APPLICABLE binds the antenna group, so a pole tip after averaging stops`() {
        val g = lossGate()
        assertEquals(Decision.Accept, g.decide(na, 0, 0))
        assertEquals(EpochReference.ANTENNA, g.bound)
        val stop = g.decide(pole, 2, 1) as Decision.Stop
        assertEquals(StopReason.REFERENCE_CHANGED, stop.reason)
    }

    @Test fun `pole tip to NOT_APPLICABLE after averaging stops, antenna and NOT_APPLICABLE mix freely`() {
        val g = lossGate().also { it.decide(pole, 0, 0) }
        assertEquals(StopReason.REFERENCE_CHANGED, (g.decide(na, 2, 1) as Decision.Stop).reason)
        val h = lossGate().also { it.decide(antenna, 0, 0) }
        assertEquals(Decision.Accept, h.decide(na, 2, 1))
        assertEquals(Decision.Accept, h.decide(antenna, 3, 2))
        val k = lossGate().also { it.decide(na, 0, 0) }
        assertEquals(Decision.Accept, k.decide(antenna, 2, 1))
    }

    @Test fun `reference changes before averaging rebind, after averaging stop`() {
        val g = lossGate()
        g.decide(na, 0, 0)
        assertEquals(Decision.Accept, g.decide(pole, 0, 1))
        assertEquals(EpochReference.POLE_TIP, g.bound)
        assertTrue(g.decide(antenna, 1, 2) is Decision.Stop)
    }

    @Test fun `unbound averaged epochs never accept a pole tip`() {
        val g = lossGate()
        assertEquals(StopReason.REFERENCE_CHANGED, (g.decide(pole, 3, 0) as Decision.Stop).reason)
    }

    @Test fun `NOT_APPLICABLE recovery clears the suspension timer`() {
        val g = lossGate().also { it.decide(antenna, 0, 0) }
        assertTrue(g.decide(unmatched, 3, 1_000) is Decision.Exclude)
        assertEquals(Decision.Accept, g.decide(na, 3, 4_000))
        assertTrue("timer restarted, not inherited", g.decide(unmatched, 4, 8_000) is Decision.Exclude)
    }

    @Test fun `alternating warning and unmatched epochs cannot dodge the interruption`() {
        val g = lossGate().also { it.decide(pole, 0, 0) }
        val warn = ev(EpochReference.POLE_TIP, matched = true, warn = true)
        assertTrue(g.decide(warn, 3, 1_000) is Decision.Exclude)
        assertTrue(g.decide(unmatched, 3, 2_000) is Decision.Exclude)
        assertTrue(g.decide(warn, 3, 4_000) is Decision.Exclude)
        assertTrue(g.decide(unmatched, 3, 6_000) is Decision.Stop)
    }

    @Test fun `a stop is terminal`() {
        val g = lossGate().also { it.decide(pole, 0, 0) }
        val stop = g.decide(antenna, 2, 1) as Decision.Stop
        assertEquals(stop, g.decide(pole, 2, 2))
        assertEquals(stop, g.decide(antenna, 0, 3))
        assertEquals(stop, g.stoppedBy)
    }

    @Test fun `admission tokens commit once, only for the latest accepted epoch, never after a stop`() {
        val g = lossGate()
        assertEquals(null, g.lastAdmission)
        g.decide(antenna, 0, 0)
        val first = g.lastAdmission!!
        assertTrue(g.commit(first))
        assertEquals("duplicate commit", false, g.commit(first))
        g.decide(antenna, 1, 1)
        val superseded = g.lastAdmission!!
        g.decide(antenna, 1, 2)
        assertEquals("superseded by a later decide", false, g.commit(superseded))
        assertEquals("from another gate", false, lossGate().commit(g.lastAdmission!!))
        g.decide(unmatched, 1, 3)
        assertEquals("an excluded epoch issues no token", null, g.lastAdmission)
        g.decide(antenna, 1, 4); val beforeStop = g.lastAdmission!!
        g.decide(pole, 1, 5)
        assertEquals("after a stop", false, g.commit(beforeStop))
        assertEquals(mapOf(EpochReference.ANTENNA to 1), g.averagedByReference)
    }
}
