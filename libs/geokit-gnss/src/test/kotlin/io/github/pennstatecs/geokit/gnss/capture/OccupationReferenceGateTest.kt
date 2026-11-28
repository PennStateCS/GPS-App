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
}
