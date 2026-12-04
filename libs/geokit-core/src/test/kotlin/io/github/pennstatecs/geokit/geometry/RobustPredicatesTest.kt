package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class RobustPredicatesTest {
    private fun naive2d(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) =
        Math.signum((ax - cx) * (by - cy) - (ay - cy) * (bx - cx)).toInt()

    @Test fun orient2dAgreesWithExactArithmeticOnRandomAndNearDegenerateInput() {
        val r = Random(1)
        repeat(20_000) {
            val ax = r.nextDouble(-1e3, 1e3); val ay = r.nextDouble(-1e3, 1e3); val bx = r.nextDouble(-1e3, 1e3); val by = r.nextDouble(-1e3, 1e3)
            // c on the line a→b, perturbed by a few ulps, offset to survey magnitudes.
            val t = r.nextDouble(); val off = 5e5
            var cx = off + ax + t * (bx - ax); var cy = off + ay + t * (by - ay)
            repeat(r.nextInt(3)) { cx = Math.nextUp(cx); cy = Math.nextDown(cy) }
            val e = RobustPredicates.exactOrient2d(ax + off, ay + off, bx + off, by + off, cx, cy)
            assertEquals(e, RobustPredicates.orient2d(ax + off, ay + off, bx + off, by + off, cx, cy))
        }
    }

    @Test fun naiveFloatingPointGetsKnownCasesWrongAndThePredicateDoesNot() {
        // Kettner et al. (2008) style grid: points p = (0.5 + i·u, 0.5 + j·u) against the line through (12, 12), (24, 24).
        val u = Math.ulp(0.5); var naiveWrong = 0; var robustWrong = 0
        for (i in 0 until 64) for (j in 0 until 64) {
            val px = 0.5 + i * u; val py = 0.5 + j * u
            val exact = RobustPredicates.exactOrient2d(px, py, 12.0, 12.0, 24.0, 24.0)
            if (naive2d(px, py, 12.0, 12.0, 24.0, 24.0) != exact) naiveWrong++
            if (RobustPredicates.orient2d(px, py, 12.0, 12.0, 24.0, 24.0) != exact) robustWrong++
        }
        assertTrue("naive errors $naiveWrong", naiveWrong > 0); assertEquals(0, robustWrong)
        // The exact answer on this grid: sign of (py − px), since the line is y = x.
        assertEquals(0, RobustPredicates.orient2d(0.5, 0.5, 12.0, 12.0, 24.0, 24.0))
        assertEquals(1, RobustPredicates.orient2d(0.0, 0.0, 1.0, 0.0, 0.0, 1.0))
    }

    @Test fun orient3dAndIncircleAgreeWithExactAndHaveTheDocumentedSigns() {
        val o = Vector3(0.0, 0.0, 0.0); val x = Vector3(1.0, 0.0, 0.0); val y = Vector3(0.0, 1.0, 0.0)
        assertEquals(1, RobustPredicates.orient3d(o, x, y, Vector3(0.0, 0.0, -1.0)))
        assertEquals(-1, RobustPredicates.orient3d(o, x, y, Vector3(0.0, 0.0, 1.0)))
        assertEquals(1, RobustPredicates.incircle(0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 0.3, 0.3))
        assertEquals(0, RobustPredicates.incircle(0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        assertEquals(-1, RobustPredicates.incircle(0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 2.0, 2.0))
        val r = Random(2)
        repeat(5000) {
            // Nearly coplanar: d on the plane z = 0.1x + 0.2y + 300 of a, b, c (rounded), at large offsets.
            fun p(px: Double, py: Double) = Vector3(4e6 + px, 5e5 + py, 300.0 + 0.1 * px + 0.2 * py)
            val a = p(r.nextDouble(100.0), r.nextDouble(100.0)); val b = p(r.nextDouble(100.0), r.nextDouble(100.0))
            val c = p(r.nextDouble(100.0), r.nextDouble(100.0)); val d = p(r.nextDouble(100.0), r.nextDouble(100.0))
            assertEquals(RobustPredicates.exactOrient3d(a, b, c, d), RobustPredicates.orient3d(a, b, c, d))
            // Nearly cocircular: d on the unit circle through three others (rounded).
            fun q(t: Double) = doubleArrayOf(kotlin.math.cos(t), kotlin.math.sin(t))
            val (qa, qb, qc, qd) = List(4) { q(r.nextDouble(0.0, 2 * Math.PI)) }
            assertEquals(RobustPredicates.exactIncircle(qa[0], qa[1], qb[0], qb[1], qc[0], qc[1], qd[0], qd[1]),
                RobustPredicates.incircle(qa[0], qa[1], qb[0], qb[1], qc[0], qc[1], qd[0], qd[1]))
        }
    }

    @Test fun segmentIntersectionHandlesTouchingAndCollinearOverlap() {
        assertTrue(RobustPredicates.segmentsIntersect(0.0, 0.0, 2.0, 2.0, 0.0, 2.0, 2.0, 0.0))
        assertTrue(RobustPredicates.segmentsIntersect(0.0, 0.0, 2.0, 0.0, 2.0, 0.0, 3.0, 1.0))   // endpoint touch
        assertTrue(RobustPredicates.segmentsIntersect(0.0, 0.0, 2.0, 0.0, 1.0, 0.0, 3.0, 0.0))   // collinear overlap
        assertFalse(RobustPredicates.segmentsIntersect(0.0, 0.0, 1.0, 0.0, 2.0, 0.0, 3.0, 0.0))  // collinear disjoint
        assertFalse(RobustPredicates.segmentsIntersect(0.0, 0.0, 1.0, 1.0, 0.0, 1.0, 0.4, 0.6 + 1e-15))
        assertThrows(IllegalArgumentException::class.java) { RobustPredicates.orient2d(Double.NaN, 0.0, 0.0, 0.0, 0.0, 0.0) }
    }

    @Test fun underflowingAndOverflowingInputStillGivesExactSigns() {
        val rnd = Random(1)
        // Coordinates where products underflow (≈1e-108 for orient3d's cubes, ≈1e-80 for incircle's quartics), and where
        // differences overflow. The fast path returned wrong orient3d signs here before the guard.
        for (s in listOf(1e-108, 5e-108, 1e-80, 3e-81, 1e-160, 1e300)) repeat(5_000) {
            fun u() = rnd.nextDouble(-s, s)
            val a = Vector3(u(), u(), u()); val b = Vector3(u(), u(), u()); val c = Vector3(u(), u(), u()); val d = Vector3(u(), u(), u())
            assertEquals(RobustPredicates.exactOrient3d(a, b, c, d), RobustPredicates.orient3d(a, b, c, d))
            assertEquals(RobustPredicates.exactIncircle(a.x, a.y, b.x, b.y, c.x, c.y, d.x, d.y), RobustPredicates.incircle(a.x, a.y, b.x, b.y, c.x, c.y, d.x, d.y))
            assertEquals(RobustPredicates.exactOrient2d(a.x, a.y, b.x, b.y, c.x, c.y), RobustPredicates.orient2d(a.x, a.y, b.x, b.y, c.x, c.y))
        }
        // Subnormal coordinates.
        assertEquals(1, RobustPredicates.orient2d(0.0, 0.0, Double.MIN_VALUE, 0.0, 0.0, Double.MIN_VALUE))
        assertEquals(0, RobustPredicates.orient2d(0.0, 0.0, Double.MIN_VALUE, Double.MIN_VALUE, 2 * Double.MIN_VALUE, 2 * Double.MIN_VALUE))
        // Differences that overflow: 1.5e308 − (−1.5e308).
        assertEquals(1, RobustPredicates.orient2d(-1.5e308, -1.5e308, 1.5e308, -1.5e308, 0.0, 1.5e308))
    }
}
