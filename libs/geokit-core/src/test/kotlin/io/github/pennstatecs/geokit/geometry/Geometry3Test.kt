package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.random.Random

class Geometry3Test {
    private val r = Random(5)
    private fun v(s: Double = 10.0) = Vector3(r.nextDouble(-s, s), r.nextDouble(-s, s), r.nextDouble(-s, s))

    @Test fun lineSegmentAndPlaneDistances() {
        val a = Vector3(0.0, 0.0, 0.0); val b = Vector3(10.0, 0.0, 0.0)
        val p = Vector3(13.0, 4.0, 0.0)
        assertEquals(4.0, Geometry3.closestOnLine(p, a, b).distance, 1e-15)
        assertEquals(1.3, Geometry3.closestOnLine(p, a, b).parameter, 1e-15)
        assertEquals(5.0, Geometry3.closestOnSegment(p, a, b).distance, 1e-15)
        assertEquals(1.0, Geometry3.closestOnSegment(p, a, b).parameter, 0.0)
        assertEquals(kotlin.math.hypot(13.0, 4.0), Geometry3.closestOnSegment(p, a, a).distance, 1e-15)  // degenerate segment
        assertThrows(IllegalArgumentException::class.java) { Geometry3.closestOnLine(p, a, a) }
        val plane = Plane3.throughPoints(Vector3(0.0, 0.0, 2.0), Vector3(1.0, 0.0, 2.0), Vector3(0.0, 1.0, 2.0))!!
        assertEquals(3.0, plane.signedDistance(Vector3(5.0, -7.0, 5.0)), 1e-15)
        assertEquals(-1.0, plane.signedDistance(Vector3(0.0, 0.0, 1.0)), 1e-15)
        assertEquals(2.0, plane.project(Vector3(5.0, -7.0, 5.0)).z, 1e-15)
        assertNull(Plane3.throughPoints(a, b, Vector3(20.0, 0.0, 0.0)))
    }

    @Test fun closestOnTriangleMatchesBruteForceInEveryRegion() {
        repeat(300) {
            val a = v(); val b = v(); val c = v(); val p = v(20.0)
            val got = Geometry3.closestOnTriangle(p, a, b, c)
            // Brute force over a dense barycentric grid, then confirm no grid point is closer than the exact answer.
            var best = Double.POSITIVE_INFINITY
            val steps = 60
            for (i in 0..steps) for (j in 0..steps - i) {
                val u = i.toDouble() / steps; val w = j.toDouble() / steps
                best = minOf(best, (p - (a * (1 - u - w) + b * u + c * w)).norm)
            }
            assertTrue("exact ${got.distance} vs grid $best", got.distance <= best + 1e-12)
            val bc = got.barycentric!!
            assertEquals(1.0, bc.sum(), 1e-12); assertTrue(bc.all { it >= -1e-12 })
            assertEquals(got.distance, (p - got.point).norm, 1e-12)
        }
        // Interior projection.
        val t = Geometry3.closestOnTriangle(Vector3(0.2, 0.2, 3.0), Vector3.ZERO, Vector3.X, Vector3.Y)
        assertEquals(3.0, t.distance, 1e-15)
        // Degenerate (collinear) triangle falls back to edges.
        val d = Geometry3.closestOnTriangle(Vector3(1.0, 1.0, 0.0), Vector3.ZERO, Vector3.X, Vector3.X * 2.0)
        assertEquals(1.0, d.distance, 1e-15)
    }

    @Test fun skewLines() {
        val (p, q) = Geometry3.lineToLine(Vector3.ZERO, Vector3.X, Vector3(0.0, 0.0, 3.0), Vector3(0.0, 1.0, 3.0))!!
        assertEquals(3.0, (p - q).norm, 1e-15)
        assertNull(Geometry3.lineToLine(Vector3.ZERO, Vector3.X, Vector3.Y, Vector3.Y + Vector3.X))
    }

    @Test fun planeFitRecoversTiltedPlaneAtProjectedCoordinates() {
        val origin = Vector3(500_000.0, 4_500_000.0, 350.0)
        val normal = Vector3(0.1, -0.05, 1.0).unit()
        val u = (normal cross Vector3.X).unit(); val w = normal cross u
        val pts = (0 until 200).map {
            origin + u * r.nextDouble(-20.0, 20.0) + w * r.nextDouble(-20.0, 20.0) + normal * ((r.nextDouble() - 0.5) * 0.004)
        }
        val fit = GeometricFit.plane(pts)
        assertEquals(1.0, abs(fit.plane.normal dot normal), 1e-9)
        // Orthogonal regression is optimal: its RMS cannot exceed the RMS about the true plane.
        val trueRms = kotlin.math.sqrt(pts.sumOf { val d = normal dot (it - origin); d * d } / pts.size)
        assertTrue("${fit.rmsDistance} vs $trueRms", fit.rmsDistance <= trueRms + 1e-12)
        assertTrue(fit.maxDistance < 0.0025)
        assertTrue(fit.peakToValley in 0.003..0.005)
        assertTrue(fit.conditioning < 1e-6)
        assertThrows(IllegalArgumentException::class.java) { GeometricFit.plane(listOf(Vector3.ZERO, Vector3.X, Vector3.X * 2.0)) }
    }

    @Test fun lineFitAndPlumbness() {
        // A 6 m column leaning 12 mm over its height toward +X.
        val pts = (0..12).map { Vector3(0.012 * it / 12.0 + 100.0, 200.0, 0.5 * it) }
        val fit = GeometricFit.line(pts)
        assertEquals(0.0, fit.maxDistance, 1e-12)
        val (angle, ratio) = GeometricFit.inclinationFromVertical(fit)
        assertEquals(0.002, ratio, 1e-12)
        assertEquals(atan(0.002), angle, 1e-12)
        assertThrows(IllegalArgumentException::class.java) { GeometricFit.line(listOf(Vector3.X, Vector3.X)) }
    }

    @Test fun symmetricEigenDecomposition() {
        repeat(200) {
            val q = Rotation3.fromAxisAngle(v(), r.nextDouble(0.0, PI)).matrixRowMajor()
            val lam = doubleArrayOf(r.nextDouble(-5.0, 5.0), r.nextDouble(-5.0, 5.0), r.nextDouble(-5.0, 5.0))
            val m = DoubleArray(9) { k -> (0..2).sumOf { q[(k / 3) * 3 + it] * lam[it] * q[(k % 3) * 3 + it] } }
            val (vals, vecs) = SymmetricEigen3.decompose(m)
            val sorted = lam.sortedArray()
            for (i in 0..2) assertEquals(sorted[i], vals[i], 1e-12)
            for (i in 0..2) {
                val x = vecs[i]
                val mx = Vector3(m[0] * x.x + m[1] * x.y + m[2] * x.z, m[3] * x.x + m[4] * x.y + m[5] * x.z, m[6] * x.x + m[7] * x.y + m[8] * x.z)
                assertEquals(0.0, (mx - x * vals[i]).norm, 1e-11)
            }
            assertEquals(1.0, (vecs[0] cross vecs[1]) dot vecs[2], 1e-12)
        }
        assertNotNull(SymmetricEigen3.decompose(DoubleArray(9)))  // zero matrix
        assertThrows(IllegalArgumentException::class.java) { SymmetricEigen3.decompose(doubleArrayOf(1.0, 2.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)) }
    }
}
