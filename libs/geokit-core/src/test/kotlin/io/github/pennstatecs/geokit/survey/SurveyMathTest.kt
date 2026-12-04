package io.github.pennstatecs.geokit.survey

import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class IntersectionsTest {
    private fun p(e: Double, n: Double) = SurveyPoint2D(e, n)
    private val big = p(512_345.0, 4_567_890.0)
    private fun off(e: Double, n: Double) = p(big.eastM + e, big.northM + n)

    @Test fun bearingBearing() {
        // From (0,0) on 45° and from (10,0) on 315° meet at (5,5), 5√2 along each.
        val r = Intersections.bearingBearing(off(0.0, 0.0), 45.0, off(10.0, 0.0), 315.0).points.single()
        assertEquals(5.0, r.point.eastM - big.eastM, 1e-9); assertEquals(5.0, r.point.northM - big.northM, 1e-9)
        assertEquals(5 * sqrt(2.0), r.parameterA!!, 1e-12); assertEquals(5 * sqrt(2.0), r.parameterB!!, 1e-12)
        // Behind the second point: negative parameter.
        val behind = Intersections.bearingBearing(p(0.0, 0.0), 0.0, p(5.0, 10.0), 90.0).points.single()
        assertEquals(-5.0, behind.parameterB!!, 1e-12); assertEquals(10.0, behind.parameterA!!, 1e-12)
        assertTrue(Intersections.bearingBearing(p(0.0, 0.0), 30.0, p(1.0, 0.0), 210.0).points.isEmpty())   // parallel
    }

    @Test fun bearingDistance() {
        val two = Intersections.bearingDistance(off(-10.0, 3.0), 90.0, off(0.0, 0.0), 5.0)
        assertEquals(listOf(-4.0, 4.0), two.points.map { it.point.eastM - big.eastM }.map { Math.round(it * 1e9) / 1e9 })
        assertEquals(6.0, two.points[0].parameterA!!, 1e-12); assertFalse(two.tangent)
        val t = Intersections.bearingDistance(p(-10.0, 5.0), 90.0, p(0.0, 0.0), 5.0)
        assertTrue(t.tangent); assertEquals(0.0, t.points.single().point.eastM, 1e-12)
        assertTrue(Intersections.bearingDistance(p(-10.0, 5.1), 90.0, p(0.0, 0.0), 5.0).points.isEmpty())
        // Near tangency: offset r − g gives half-chord √(g(2r − g)), computed without the cancellation of √(r² − p²).
        // Condition number r/h ≈ 1600 times the perpendicular-distance rounding (cos 90° ≈ 6e-17 over 10 m ≈ 6e-16) gives ~1e-12.
        val y = 5.0 - 1e-6; val g = 5.0 - y   // exact (Sterbenz)
        val near = Intersections.bearingDistance(p(-10.0, y), 90.0, p(0.0, 0.0), 5.0)
        assertEquals(sqrt(g * (10.0 - g)), near.points[1].point.eastM, 2e-12)
    }

    @Test fun distanceDistance() {
        val r = Intersections.distanceDistance(off(0.0, 0.0), 5.0, off(8.0, 0.0), 5.0)
        // c1 → c2 is east; right of east is south.
        assertEquals(-3.0, r.points[0].point.northM - big.northM, 1e-9); assertEquals(3.0, r.points[1].point.northM - big.northM, 1e-9)
        assertEquals(4.0, r.points[0].point.eastM - big.eastM, 1e-9)
        val ext = Intersections.distanceDistance(p(0.0, 0.0), 3.0, p(5.0, 0.0), 2.0)
        assertTrue(ext.tangent); assertEquals(3.0, ext.points.single().point.eastM, 1e-12)
        val inner = Intersections.distanceDistance(p(0.0, 0.0), 1.0, p(2.0, 0.0), 3.0)   // c1 inside c2, touching at (−1, 0)
        assertTrue(inner.tangent); assertEquals(-1.0, inner.points.single().point.eastM, 1e-12)
        assertTrue(Intersections.distanceDistance(p(0.0, 0.0), 1.0, p(5.0, 0.0), 1.0).points.isEmpty())
        assertTrue(Intersections.distanceDistance(p(0.0, 0.0), 1.0, p(0.5, 0.0), 3.0).points.isEmpty())
        assertTrue(Intersections.distanceDistance(p(0.0, 0.0), 1.0, p(0.0, 0.0), 1.0).points.isEmpty())
        // Every reported point lies on both circles.
        for (q in Intersections.distanceDistance(p(1.0, 2.0), 7.3, p(-4.0, 9.5), 4.1).points) {
            assertEquals(7.3, Intersections.toPolar(p(1.0, 2.0), q.point).first, 1e-12); assertEquals(4.1, Intersections.toPolar(p(-4.0, 9.5), q.point).first, 1e-12)
        }
        assertThrows(IllegalArgumentException::class.java) { Intersections.distanceDistance(p(0.0, 0.0), -1.0, p(1.0, 0.0), 1.0) }
    }

    @Test fun polarRoundTrip() {
        val q = Intersections.fromPolar(big, 123.456, 211.5)
        val (d, b) = Intersections.toPolar(big, q)
        assertEquals(123.456, d, 1e-9); assertEquals(211.5, b!!, 1e-9); assertNull(Intersections.toPolar(big, big).second)
    }
}

class PlanarPolygonsTest {
    private fun p(e: Double, n: Double) = SurveyPoint2D(e + 600_000.0, n + 4_400_000.0)
    private val l = listOf(p(0.0, 0.0), p(2.0, 0.0), p(2.0, 1.0), p(1.0, 1.0), p(1.0, 2.0), p(0.0, 2.0))

    @Test fun centroidOfLShape() {
        // Area 3: squares centred (0.5,0.5), (1.5,0.5), (0.5,1.5) → (5/6, 5/6), either winding.
        for (v in listOf(l, l.reversed())) {
            val c = PlanarPolygons.centroid(v)
            assertEquals(5.0 / 6, c.eastM - 600_000.0, 1e-9); assertEquals(5.0 / 6, c.northM - 4_400_000.0, 1e-9)
        }
        assertThrows(IllegalArgumentException::class.java) { PlanarPolygons.centroid(listOf(p(0.0, 0.0), p(1.0, 0.0), p(2.0, 0.0))) }
    }

    @Test fun containment() {
        assertEquals(Containment.INSIDE, PlanarPolygons.contains(l, p(0.5, 1.5)))
        assertEquals(Containment.OUTSIDE, PlanarPolygons.contains(l, p(1.5, 1.5)))   // the notch
        assertEquals(Containment.BOUNDARY, PlanarPolygons.contains(l, p(1.0, 1.5)))
        assertEquals(Containment.BOUNDARY, PlanarPolygons.contains(l, p(2.0, 0.0)))   // vertex
        assertEquals(Containment.BOUNDARY, PlanarPolygons.contains(l, p(1.0005, 1.5), 0.001))
        assertEquals(Containment.INSIDE, PlanarPolygons.contains(l.reversed(), p(0.5, 0.5)))
        // A ray through a vertex is counted once.
        assertEquals(Containment.INSIDE, PlanarPolygons.contains(l, p(0.5, 1.0)))
        assertEquals(Containment.OUTSIDE, PlanarPolygons.contains(l, p(-0.5, 1.0)))
    }

    @Test fun simplicity() {
        assertTrue(PlanarPolygons.isSimple(l)); assertTrue(PlanarPolygons.isSimple(l + l.first()))
        val bowtie = listOf(p(0.0, 0.0), p(1.0, 1.0), p(1.0, 0.0), p(0.0, 1.0))
        assertFalse(PlanarPolygons.isSimple(bowtie))
        assertFalse(PlanarPolygons.isSimple(listOf(p(0.0, 0.0), p(2.0, 0.0), p(1.0, 0.0), p(1.0, 1.0))))   // fold-back
        assertFalse(PlanarPolygons.isSimple(listOf(p(0.0, 0.0), p(2.0, 0.0), p(2.0, 2.0), p(1.0, 0.0), p(0.0, 2.0))))   // vertex on an edge
    }

    @Test fun convexHull() {
        val pts = l + listOf(p(1.0, 0.0), p(0.5, 0.5), p(2.0, 0.0))
        val hull = PlanarPolygons.convexHull(pts).map { (it.eastM - 600_000.0) to (it.northM - 4_400_000.0) }
        assertEquals(listOf(0.0 to 0.0, 2.0 to 0.0, 2.0 to 1.0, 1.0 to 2.0, 0.0 to 2.0), hull)
        assertEquals(2, PlanarPolygons.convexHull(listOf(p(0.0, 0.0), p(1.0, 1.0), p(2.0, 2.0))).size)
        assertTrue(PlanarPolygons.convexHull(emptyList()).isEmpty())
    }
}

class ConstructionChecksTest {
    @Test fun angularChecks() {
        // 1 mm over 10 m out of parallel.
        val d = ConstructionChecks.parallelism(Vector3(10.0, 0.0, 0.0), Vector3(-10.0, 0.001, 0.0), 10.0)
        assertEquals(0.001, d.linearDeviationM, 1e-12); assertTrue(d.within(0.0011)); assertFalse(d.within(0.0009))
        assertEquals(Math.toDegrees(Math.atan(1e-4)), ConstructionChecks.perpendicularity(Vector3.X, Vector3(1e-4, 1.0, 0.0)).deviationDeg, 1e-15)
        assertEquals(0.0, ConstructionChecks.perpendicularity(Vector3.X, Vector3.Z).deviationDeg, 0.0)
        assertEquals(0.002, ConstructionChecks.plumbness(Vector3(0.002, 0.0, 1.0), overLengthM = 1.0).linearDeviationM, 1e-15)
        assertEquals(0.003, ConstructionChecks.horizontality(Vector3(1.0, 0.0, -0.003)).linearDeviationM, 1e-15)
        assertThrows(IllegalArgumentException::class.java) { ConstructionChecks.parallelism(Vector3.X, Vector3.Y, -1.0) }
    }

    @Test fun levelness() {
        // Slab dropping 5 mm per metre toward +X (east), plus a 1 mm bump.
        val pts = listOf(0.0 to 0.0, 4.0 to 0.0, 4.0 to 3.0, 0.0 to 3.0, 2.0 to 1.5).map { (x, y) -> Vector3(x, y, 10.0 - 0.005 * x) }
        val lv = ConstructionChecks.levelness(pts)
        assertEquals(Math.toDegrees(Math.atan(0.005)), lv.tiltDeg, 1e-9); assertEquals(90.0, lv.downhillBearingDeg!!, 1e-6)
        assertEquals(0.02, lv.heightRangeM, 1e-12); assertEquals(0.0, lv.flatnessMaxM, 1e-12)
        val flat = ConstructionChecks.levelness(listOf(Vector3(0.0, 0.0, 1.0), Vector3(1.0, 0.0, 1.0), Vector3(0.0, 1.0, 1.0)))
        assertEquals(0.0, flat.tiltDeg, 0.0); assertNull(flat.downhillBearingDeg)
        assertThrows(IllegalArgumentException::class.java) { ConstructionChecks.levelness(pts.take(2)) }
    }
}
