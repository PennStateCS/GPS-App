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

    @Test fun `not applicable epochs are admitted without binding`() {
        val g = gate()
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.NOT_APPLICABLE), 5, 0))
        assertNull(g.bound)
    }

    @Test fun `antenna and pole tip are never averaged together`() {
        val g = gate()
        assertEquals(Decision.Accept, g.decide(ev(EpochReference.ANTENNA_UNCERTAIN), 0, 0))
        assertEquals(EpochReference.ANTENNA, g.bound)
        assertTrue(g.uncertainAdmitted)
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
        val pole = lossGate().also { it.decide(ev(EpochReference.POLE_TIP, matched = true), 0, 0) }
        assertEquals("before averaging: harmless", Decision.Accept, pole.decide(ev(EpochReference.NOT_APPLICABLE), 0, 1))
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
        g.decide(confirmed, 0, 1); g.commit(confirmed)
        assertEquals(false, g.uncertainAveraged)
        assertEquals(mapOf(EpochReference.ANTENNA to 1), g.averagedByReference)
        g.decide(uncertain, 1, 2); g.commit(uncertain)
        assertEquals(true, g.uncertainAveraged)
    }
}
