package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.capture.HeightAdmission.Transition
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** SYNTHETIC fixes: height-validity admission (invalid vertical accuracy, recovery, zero separation). */
class HeightAdmissionTest {

    private fun fix(vAcc: Double?, msl: Double? = 395.539, sep: Double? = -33.145, stdUp: Double? = vAcc) = Fix(
        provider = Provider.EXTERNAL_TCP, timeUtc = Instant.EPOCH, timestampSource = TimestampSource.GNSS_PROVIDER,
        latDeg = 41.3, lonDeg = -76.0,
        altEllipsoidalM = if (msl != null && sep != null) msl + sep else null, altMslM = msl, geoidSeparationM = sep,
        hDop = 1.0, vDop = null, pDop = null, hAccM = 0.01, vAccM = vAcc,
        stdDevEastM = 0.01, stdDevNorthM = 0.01, stdDevUpM = stdUp,
        rtkStatus = RtkStatus.FIX, satsUsed = 20, satsVisible = 30, diffAgeS = 1.0, speedMps = null, courseDeg = null,
    )

    @Test fun `invalid epochs are rejected with one interrupted and one resumed transition`() {
        val a = HeightAdmission()
        val d = listOf(0.016, 999.0, 999.0, 0.018, 0.018).map { a.admit(fix(it)) }
        assertEquals(listOf(true, false, false, true, true), d.map { it.admitted })
        assertEquals(listOf(emptyList(), listOf(Transition.Interrupted(999.0)), emptyList(),
            listOf(Transition.Resumed(2)), emptyList()), d.map { it.transitions })
        assertEquals(2, a.excludedEpochs)
        assertFalse(a.invalidNow)
    }

    @Test fun `the vertical std dev alone can mark an epoch invalid`() {
        val a = HeightAdmission()
        val d = a.admit(fix(vAcc = null, stdUp = 999.0))
        assertFalse(d.admitted)
        assertEquals(listOf(Transition.Interrupted(999.0)), d.transitions)
    }

    @Test fun `missing vertical accuracy is not invalid`() {
        assertTrue(HeightAdmission().admit(fix(null)).admitted)
    }

    @Test fun `zero separation is admitted and reported once, also on the resuming epoch`() {
        val a = HeightAdmission()
        assertFalse(a.admit(fix(999.0, sep = 0.0)).admitted)
        val resumed = a.admit(fix(0.02, sep = 0.0))
        assertTrue(resumed.admitted)
        assertEquals(listOf(Transition.Resumed(1), Transition.SeparationZero), resumed.transitions)
        assertEquals(emptyList<Transition>(), a.admit(fix(0.02, sep = 0.0)).transitions)
    }
}
