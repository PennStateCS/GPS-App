package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

class HorizontalAlignmentTest {
    private val q = PI / 2 * 100   // quarter circle of radius 100
    // North along x = 100, a left quarter turn about the origin, then west along y = 100. Large grid offsets added.
    private val e0 = 600_000.0; private val n0 = 4_400_000.0
    private val road = HorizontalAlignment(listOf(
        HorizontalElement.Line(e0 + 100.0, n0 - 200.0, e0 + 100.0, n0),
        HorizontalElement.Arc(e0 + 100.0, n0, e0, n0, q, clockwise = false),
        HorizontalElement.Line(e0, n0 + 100.0, e0 - 200.0, n0 + 100.0),
    ), startStationM = 1000.0)

    @Test fun arcGeometryMatchesAnalyticValues() {
        val ccw = HorizontalElement.Arc(100.0, 0.0, 0.0, 0.0, q, clockwise = false)
        assertEquals(0.0, ccw.start.bearingDeg, 1e-12); assertEquals(270.0, ccw.end.bearingDeg, 1e-9)
        assertEquals(0.0, ccw.end.eastM, 1e-12); assertEquals(100.0, ccw.end.northM, 1e-12)
        assertEquals(0.01, ccw.start.curvature, 0.0)
        val mid = ccw.pointAt(q / 2, offset = 10.0)   // right of a left turn is outward
        assertEquals(110.0 / sqrt(2.0), mid.eastM, 1e-12); assertEquals(315.0, mid.bearingDeg, 1e-9)
        val cw = HorizontalElement.Arc(100.0, 0.0, 0.0, 0.0, q, clockwise = true)
        assertEquals(180.0, cw.start.bearingDeg, 1e-12); assertEquals(-100.0, cw.end.northM, 1e-12); assertEquals(-0.01, cw.start.curvature, 0.0)
        assertEquals(90.0 / sqrt(2.0), cw.pointAt(q / 2, 10.0).eastM, 1e-12)   // right of a right turn is inward
        val p = ccw.project(50.0, 50.0)
        assertEquals(q / 2, p.along, 1e-12); assertEquals(50 * sqrt(2.0) - 100, p.offset, 1e-12); assertTrue(p.interior)
        val outside = ccw.project(100.0, -30.0)
        assertFalse(outside.interior); assertEquals(0.0, outside.along, 0.0); assertEquals(30.0, outside.distance, 1e-12)
        assertTrue(ccw.project(0.0, 0.0).degenerate)
    }

    @Test fun arcConstructionAndValidation() {
        val a = HorizontalElement.Arc.fromStartEndCentre(100.0, 0.0, 0.0, 100.0, 0.0, 0.0, clockwise = false)
        assertEquals(q, a.lengthM, 1e-9)
        assertEquals(3 * q, HorizontalElement.Arc.fromStartEndCentre(100.0, 0.0, 0.0, 100.0, 0.0, 0.0, clockwise = true).lengthM, 1e-9)
        assertEquals(4 * q, HorizontalElement.Arc.fromStartEndCentre(100.0, 0.0, 100.0, 0.0, 0.0, 0.0, clockwise = true).lengthM, 1e-9)
        assertThrows(IllegalArgumentException::class.java) { HorizontalElement.Arc.fromStartEndCentre(100.0, 0.0, 0.0, 101.0, 0.0, 0.0, false) }
        assertThrows(IllegalArgumentException::class.java) { HorizontalElement.Arc(100.0, 0.0, 0.0, 0.0, 5 * q, false) }
        assertThrows(IllegalArgumentException::class.java) { HorizontalElement.Line(1.0, 1.0, 1.0, 1.0) }
    }

    @Test fun compositeStationingIsContinuousAndInvertible() {
        assertTrue(road.isContinuous)
        assertEquals(400.0 + q, road.lengthM, 1e-9)
        val atCurveMid = road.pointAt(1200.0 + q / 2)
        assertEquals(e0 + 100 / sqrt(2.0), atCurveMid.eastM, 1e-9); assertEquals(315.0, atCurveMid.bearingDeg, 1e-9)
        val r = Random(3)
        repeat(300) {
            val s = 1000.0 + r.nextDouble(0.0, road.lengthM); val o = r.nextDouble(-20.0, 20.0)
            val p = road.pointAt(s, o)
            val back = road.stationOffset(p.eastM, p.northM)
            assertTrue(back.isUnique)
            assertEquals(s, back.stationM, 1e-7); assertEquals(o, back.offsetM, 1e-8)
        }
        // End extensions along the end tangents.
        val before = road.stationOffset(e0 + 103.0, n0 - 250.0)
        assertTrue(before.beyondStart); assertEquals(950.0, before.stationM, 1e-9); assertEquals(3.0, before.offsetM, 1e-9)
        val p = road.pointAt(road.endStationM + 10.0, -2.0)
        assertEquals(e0 - 210.0, p.eastM, 1e-9); assertEquals(n0 + 98.0, p.northM, 1e-9)
        assertTrue(road.stationOffset(p.eastM, p.northM).beyondEnd)
    }

    @Test fun ambiguousProjectionsAreReported() {
        val corner = HorizontalAlignment.fromVertices(listOf(SurveyPoint2D(0.0, 0.0), SurveyPoint2D(0.0, 100.0), SurveyPoint2D(100.0, 100.0)))
        val inside = corner.stationOffset(5.0, 95.0)   // inside the bend, equidistant from both legs
        assertFalse(inside.isUnique); assertEquals(95.0, inside.stationM, 1e-9); assertEquals(listOf(105.0), inside.alternativeStationsM.map { Math.round(it * 1e6) / 1e6 })
        assertTrue(corner.stationOffset(1.0, 50.0).isUnique)
        // Self-crossing polyline: the crossing point lies on the alignment twice.
        val cross = HorizontalAlignment.fromVertices(listOf(SurveyPoint2D(0.0, 0.0), SurveyPoint2D(10.0, 10.0), SurveyPoint2D(10.0, 0.0), SurveyPoint2D(0.0, 10.0)))
        val x = cross.stationOffset(5.0, 5.0)
        assertEquals(0.0, x.distanceM, 1e-12); assertFalse(x.isUnique)
        // Arc centre: the whole curve is equidistant.
        assertFalse(road.stationOffset(e0, n0).isUnique)
    }

    @Test fun discontinuitiesAreReported() {
        val broken = HorizontalAlignment(listOf(
            HorizontalElement.Line(0.0, 0.0, 0.0, 100.0),
            HorizontalElement.Line(0.5, 100.0, 0.5, 200.0),          // 0.5 m gap
            HorizontalElement.Line(0.5, 200.0, 50.5, 250.0),          // 45° kink
        ))
        assertEquals(2, broken.discontinuities.size)
        assertEquals(0.5, broken.discontinuities[0].gapM, 1e-12)
        assertEquals(45.0, broken.discontinuities[1].deflectionDeg, 1e-9)
        assertEquals(300.0 + 50 * sqrt(2.0) - 100.0 + 0.0, broken.lengthM, 1e-9)
    }
}
