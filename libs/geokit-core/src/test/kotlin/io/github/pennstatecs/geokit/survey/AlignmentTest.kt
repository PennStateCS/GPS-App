package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class AlignmentTest {
    // North 100 m, then east 50 m, starting at station 1+000 on large grid coordinates.
    private val e0 = 600_000.0; private val n0 = 4_400_000.0
    private val a = PolylineAlignment(listOf(SurveyPoint2D(e0, n0), SurveyPoint2D(e0, n0 + 100.0), SurveyPoint2D(e0 + 50.0, n0 + 100.0)), 1000.0)

    @Test fun stationOffsetSignConventionAndEnds() {
        assertEquals(150.0, a.lengthM, 0.0)
        val right = a.stationOffset(e0 + 3.0, n0 + 40.0)
        assertEquals(1040.0, right.stationM, 1e-9); assertEquals(3.0, right.offsetM, 1e-9)
        assertEquals(0, right.segmentIndex); assertEquals(0.0, right.bearingDeg, 1e-12)
        val left = a.stationOffset(e0 - 2.0, n0 + 40.0)
        assertEquals(-2.0, left.offsetM, 1e-9)
        val second = a.stationOffset(e0 + 20.0, n0 + 95.0)   // south of an eastbound leg is its right
        assertEquals(1120.0, second.stationM, 1e-9); assertEquals(5.0, second.offsetM, 1e-9)
        assertEquals(90.0, second.bearingDeg, 1e-12)
        val before = a.stationOffset(e0 + 1.0, n0 - 10.0)
        assertTrue(before.beyondStart); assertEquals(990.0, before.stationM, 1e-9); assertEquals(1.0, before.offsetM, 1e-9)
        val after = a.stationOffset(e0 + 70.0, n0 + 100.0)
        assertTrue(after.beyondEnd); assertEquals(1170.0, after.stationM, 1e-9)
        // Outside corner: nearest is the shared vertex, station at the vertex, offset = distance, sign by side (left).
        val corner = a.stationOffset(e0 - 3.0, n0 + 104.0)
        assertEquals(1100.0, corner.stationM, 1e-9); assertEquals(-5.0, corner.offsetM, 1e-9)
        assertFalse(corner.beyondStart || corner.beyondEnd)
    }

    @Test fun pointAtInvertsStationOffset() {
        val r = Random(9)
        repeat(200) {
            val s = r.nextDouble(1000.0, 1150.0); val o = r.nextDouble(-4.0, 4.0)
            val p = a.pointAt(s, o)
            val back = a.stationOffset(p.eastM, p.northM)
            // Inside corners can be closer to the other leg; only check points clearly within one leg.
            if (s in 1005.0..1095.0 || s in 1105.0..1150.0) {
                assertEquals(s, back.stationM, 1e-8); assertEquals(o, back.offsetM, 1e-8)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { PolylineAlignment(listOf(SurveyPoint2D(0.0, 0.0), SurveyPoint2D(0.0, 0.0))) }
    }
}
