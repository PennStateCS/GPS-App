package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.survey.Alignment3D
import io.github.pennstatecs.geokit.survey.HorizontalAlignment
import io.github.pennstatecs.geokit.survey.HorizontalElement
import io.github.pennstatecs.geokit.survey.Pvi
import io.github.pennstatecs.geokit.survey.VerticalProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CorridorTest {
    private val e0 = 500_000.0; private val n0 = 4_400_000.0
    private fun straight(z: Double, length: Double = 100.0) = Alignment3D(
        HorizontalAlignment(listOf(HorizontalElement.Line(e0, n0, e0 + length, n0))),
        VerticalProfile(listOf(Pvi(0.0, z), Pvi(length, z))))

    /** Planar ground z = f(e, n) over a rectangle, triangulated with jitter so section breaks fall inside faces. */
    private fun ground(w: Double = 200.0, f: (Double, Double) -> Double) =
        gridTin(20, e0 - 50, n0 - w / 2, 200.0 + 50, w, seed = 4) { x, y -> f(x + e0 - 50, y + n0 - w / 2) }

    private val flat100 = ground { _, _ -> 100.0 }
    private val road = SectionTemplate(doubleArrayOf(-5.0, 5.0), doubleArrayOf(0.0, 0.0), cutSlopeRun = 2.0, fillSlopeRun = 3.0, maxDaylightWidthM = 30.0)

    @Test fun symmetricCutOnFlatGroundIsATrapezoid() {
        val s = Corridor.section(straight(98.0), flat100, road, 50.0)
        assertTrue(s.issues.toString(), s.isComplete)
        // 2 m deep, 10 m base, 2H:1V: daylight 4 m beyond each edge; area (10 + 18)/2·2 = 28.
        assertEquals(28.0, s.cutAreaM2!!, 1e-9); assertEquals(0.0, s.fillAreaM2!!, 1e-12)
        assertEquals(0.0, s.cutCentroidOffsetM!!, 1e-9); assertNull(s.fillCentroidOffsetM)
        assertEquals(-9.0, s.design.offsetsM().first(), 1e-9); assertEquals(9.0, s.design.offsetsM().last(), 1e-9)
        val v = Corridor.volumes(Corridor.sections(straight(98.0), flat100, road, 10.0))
        assertEquals(2800.0, v.cutM3, 1e-7); assertEquals(v.cutM3, v.curvatureCorrectedCutM3, 1e-9); assertEquals(10, v.intervals)
    }

    @Test fun fillOnFlatGround() {
        val s = Corridor.section(straight(103.0), flat100, road, 30.0)
        // 3 m high, 3H:1V: base 10 + 2·9 = 28 on the ground; area (10 + 28)/2·3 = 57.
        assertEquals(57.0, s.fillAreaM2!!, 1e-9); assertEquals(0.0, s.cutAreaM2!!, 1e-12)
    }

    @Test fun tiltedGroundGivesMixedSectionMatchingTheHandCalculation() {
        // Ground rises 0.1 per metre to the RIGHT of an eastbound alignment, i.e. towards the south: z = 100 − 0.1·(n − n0).
        val tilt = ground { _, n -> 100.0 - 0.1 * (n - n0) }
        val s = Corridor.section(straight(100.0), tilt, road, 50.0)
        assertTrue(s.issues.toString(), s.isComplete)
        // Within the template: 1.25 cut right, 1.25 fill left. Right edge daylights in cut at o = 6.25 (+0.3125);
        // left edge daylights in fill at o = −5/0.7 (+0.5·(5/0.7 − 5)/2).
        assertEquals(1.25 + 0.3125, s.cutAreaM2!!, 1e-9)
        assertEquals(1.25 + 0.5 * (5 / 0.7 - 5) / 2, s.fillAreaM2!!, 1e-9)
        assertEquals(6.25, s.design.offsetsM().last(), 1e-9); assertEquals(-5 / 0.7, s.design.offsetsM().first(), 1e-9)
        assertTrue(s.cutCentroidOffsetM!! > 0 && s.fillCentroidOffsetM!! < 0)
    }

    @Test fun curvatureCorrectionIsPappusExactForAConstantOffsetSection() {
        // Left arc of radius 100 through 90°; the section is a 2 m cut entirely right of the centreline (offsets 0..10).
        val r = 100.0
        val arc = HorizontalElement.Arc(e0, n0, e0, n0 + r, Math.PI / 2 * r, clockwise = false)
        val a = Alignment3D(HorizontalAlignment(listOf(arc)), VerticalProfile(listOf(Pvi(0.0, 98.0), Pvi(Math.PI / 2 * r, 98.0))))
        val big = gridTin(30, e0 - 150, n0 - 150, 400.0, 400.0, seed = 9) { _, _ -> 100.0 }
        val t = SectionTemplate(doubleArrayOf(0.0, 10.0), doubleArrayOf(0.0, 0.0), 2.0, 2.0, 20.0)
        val secs = Corridor.sections(a, big, t, 5.0)
        assertTrue(secs.all { it.isComplete })
        val s = secs[3]
        assertEquals(28.0, s.cutAreaM2!!, 1e-9)
        // Centroid of the trapezoid from o = −4 to 14 over base 0..10: by symmetry at 5.
        assertEquals(5.0, s.cutCentroidOffsetM!!, 1e-9)
        val v = Corridor.volumes(secs)
        // Right of a left curve is outside: the centroid path radius is r + 5.
        assertEquals(28.0 * Math.PI / 2 * r, v.cutM3, 1e-6)
        assertEquals(28.0 * Math.PI / 2 * (r + 5), v.curvatureCorrectedCutM3, 1e-6)
    }

    @Test fun incompleteSectionsAreFlaggedAndSkipped() {
        // Ground only 20 m wide: the cut slope cannot daylight within it.
        val narrow = ground(w = 20.0) { _, _ -> 100.0 }
        val s = Corridor.section(straight(98.0, 100.0), narrow, road, 50.0)
        assertTrue(CorridorSectionIssue.GROUND_GAP in s.issues)
        assertNull(s.cutAreaM2)
        // A side slope that cannot reach the ground within the allowed width.
        val shortReach = SectionTemplate(doubleArrayOf(-5.0, 5.0), doubleArrayOf(0.0, 0.0), 2.0, 3.0, 3.0)
        val nd = Corridor.section(straight(98.0), flat100, shortReach, 50.0)
        assertTrue(nd.issues.containsAll(listOf(CorridorSectionIssue.NO_DAYLIGHT_LEFT, CorridorSectionIssue.NO_DAYLIGHT_RIGHT)))
        val v = Corridor.volumes(listOf(Corridor.section(straight(98.0), flat100, road, 0.0), nd, Corridor.section(straight(98.0), flat100, road, 100.0)))
        assertEquals(0, v.intervals); assertEquals(2, v.skippedIntervals)
    }

    @Test fun stackedSurfacesAreAmbiguous() {
        val lower = flat100; val upper = ground { _, _ -> 105.0 }
        val both = TriangleMesh(lower.vertices() + upper.vertices(), lower.indices() + upper.indices().map { it + lower.vertexCount }.toIntArray())
        val s = Corridor.section(straight(98.0), both, road, 50.0)
        assertTrue(CorridorSectionIssue.GROUND_AMBIGUOUS in s.issues); assertNull(s.cutAreaM2)
    }

    @Test fun swathReachingTheCentreOfCurvatureIsFlagged() {
        // Swath half-width = 10 + 20 = 30 m. With κ positive left, the centre is at offset −R; 1 + κ·o ≤ 0 there.
        val t = SectionTemplate(doubleArrayOf(0.0, 10.0), doubleArrayOf(0.0, 0.0), 2.0, 2.0, 20.0)
        val big = gridTin(30, e0 - 150, n0 - 150, 400.0, 400.0, seed = 9) { _, _ -> 100.0 }
        fun leftArc(r: Double) = Alignment3D(HorizontalAlignment(listOf(HorizontalElement.Arc(e0, n0, e0, n0 + r, Math.PI / 2 * r, clockwise = false))),
            VerticalProfile(listOf(Pvi(0.0, 98.0), Pvi(Math.PI / 2 * r, 98.0))))
        fun rightArc(r: Double) = Alignment3D(HorizontalAlignment(listOf(HorizontalElement.Arc(e0, n0, e0, n0 - r, Math.PI / 2 * r, clockwise = true))),
            VerticalProfile(listOf(Pvi(0.0, 98.0), Pvi(Math.PI / 2 * r, 98.0))))
        for (r in listOf(20.0, 30.0)) for (a in listOf(leftArc(r), rightArc(r))) {
            val s = Corridor.section(a, big, t, Math.PI / 4 * r)
            assertTrue("r = $r", CorridorSectionIssue.OFFSET_BEYOND_RADIUS in s.issues)
            assertNull(s.cutAreaM2)
            assertEquals(0, Corridor.volumes(listOf(Corridor.section(a, big, t, 0.0), s)).intervals)
        }
        // Just outside the swath: complete.
        for (a in listOf(leftArc(30.5), rightArc(30.5))) assertTrue(Corridor.section(a, big, t, Math.PI / 8 * 30.5).isComplete)
    }
}
