package app.surrealar.ui.openinar

import app.surrealar.ui.openinar.AltitudePolicy.Choice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * AR altitude selection. Behaviour change 2026-11-28: AUTO needs a valid vertical-accuracy figure (the RTK status alone
 * is not evidence; invalid figures are rejected), explicit STORED accepts unverified accuracy, and a missing point
 * height never falls back to the live antenna height.
 */
class AltitudePolicyTest {

    private fun auto(alt: Double?, vAcc: Double?) = AltitudePolicy.choose(AltitudePolicy.AUTO, alt, vAcc)
    private fun stored(alt: Double?, vAcc: Double?) = AltitudePolicy.choose(AltitudePolicy.STORED, alt, vAcc)
    private fun terrain(alt: Double?, vAcc: Double?) = AltitudePolicy.choose(AltitudePolicy.TERRAIN, alt, vAcc)

    @Test fun `AUTO uses a stored height backed by a valid accuracy within the limit`() {
        assertEquals(Choice.STORED_ACCURATE, auto(390.0, 0.03))
        assertEquals("boundary inclusive", Choice.STORED_ACCURATE, auto(390.0, AltitudePolicy.MAX_VERTICAL_ACCURACY_M))
        assertEquals(Choice.TERRAIN_INACCURATE, auto(390.0, Math.nextUp(AltitudePolicy.MAX_VERTICAL_ACCURACY_M)))
        assertEquals(Choice.TERRAIN_INACCURATE, auto(395.3, 4.2))
    }

    @Test fun `AUTO never infers accuracy from the solution type - a missing figure is unverified`() {
        // The RTK status is no longer an input: FIX, FLOAT, DGPS, SINGLE and unknown all behave alike without a figure.
        assertEquals(Choice.TERRAIN_ACCURACY_UNVERIFIED, auto(390.0, null))
    }

    @Test fun `AUTO rejects invalid accuracy figures and receiver markers`() {
        for (bad in listOf(-0.02, 0.0, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 999.0, 500.0)) {
            assertEquals("vAcc=$bad", Choice.TERRAIN_ACCURACY_INVALID, auto(390.0, bad))
        }
    }

    @Test fun `zero and negative elevations are real heights, missing ones are not`() {
        assertEquals(Choice.STORED_ACCURATE, auto(0.0, 0.02))
        assertEquals(Choice.STORED_ACCURATE, auto(-33.1, 0.02))
        for (missing in listOf(null, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertEquals("alt=$missing", Choice.TERRAIN_NO_HEIGHT, auto(missing, 0.02))
        }
        assertEquals(0.0, AltitudePolicy.storedAnchorHeightM(0.0)!!, 0.0)
        assertEquals(-33.1, AltitudePolicy.storedAnchorHeightM(-33.1)!!, 0.0)
        assertNull(AltitudePolicy.storedAnchorHeightM(null))
        assertNull(AltitudePolicy.storedAnchorHeightM(Double.NaN))
    }

    @Test fun `explicit STORED uses any finite stored height, even with unverified or invalid accuracy`() {
        for (vAcc in listOf(null, 4.2, 999.0, -1.0, Double.NaN)) {
            assertEquals("vAcc=$vAcc", Choice.STORED_FORCED, stored(390.0, vAcc))
        }
        assertEquals(Choice.STORED_FORCED, stored(0.0, null))
    }

    @Test fun `explicit STORED without a stored height goes on terrain, flagged as unavailable`() {
        for (missing in listOf(null, Double.NaN)) {
            val c = stored(missing, 0.02)
            assertEquals(Choice.TERRAIN_STORED_UNAVAILABLE, c)
            assertEquals(true, c.onTerrain)
        }
    }

    @Test fun `TERRAIN ignores stored heights`() {
        assertEquals(Choice.TERRAIN_FORCED, terrain(390.0, 0.02))
        assertEquals(Choice.TERRAIN_FORCED, terrain(null, null))
    }

    @Test fun `only stored choices leave terrain`() {
        assertEquals(setOf(Choice.STORED_ACCURATE, Choice.STORED_FORCED), Choice.entries.filter { !it.onTerrain }.toSet())
    }

    @Test fun `modes normalize, cycle and label`() {
        assertEquals(AltitudePolicy.AUTO, AltitudePolicy.normalize(null))
        assertEquals(AltitudePolicy.AUTO, AltitudePolicy.normalize("garbage"))
        assertEquals(AltitudePolicy.TERRAIN, AltitudePolicy.normalize("TERRAIN"))
        assertEquals(AltitudePolicy.STORED, AltitudePolicy.next(AltitudePolicy.AUTO))
        assertEquals(AltitudePolicy.TERRAIN, AltitudePolicy.next(AltitudePolicy.STORED))
        assertEquals(AltitudePolicy.AUTO, AltitudePolicy.next(AltitudePolicy.TERRAIN))
        assertEquals("Auto", AltitudePolicy.label("AUTO"))
    }
}
