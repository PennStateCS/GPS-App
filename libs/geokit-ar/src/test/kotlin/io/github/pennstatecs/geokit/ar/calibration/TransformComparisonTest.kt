package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class TransformComparisonTest {
    private fun p(e: Double, n: Double, u: Double = 0.0) = CalibrationPoint(e, n, u)
    private val origin = p(0.0, 0.0)
    private val pts = listOf(p(0.0, 0.0), p(10.0, 0.0), p(0.0, 20.0, 3.0), p(-5.0, -5.0, -1.0))

    /** Right-handed rotation by [deg] about unit [u], row-major. */
    private fun axisAngle(u: DoubleArray, deg: Double): DoubleArray {
        val a = Math.toRadians(deg); val c = cos(a); val s = sin(a); val t = 1 - c
        val (x, y, z) = u
        return doubleArrayOf(c + x * x * t, x * y * t - z * s, x * z * t + y * s,
            y * x * t + z * s, c + y * y * t, y * z * t - x * s, z * x * t - y * s, z * y * t + x * s, c + z * z * t)
    }
    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { k -> (0..2).sumOf { a[(k / 3) * 3 + it] * b[it * 3 + k % 3] } }
    private fun unit(v: DoubleArray) = sqrt(v.sumOf { it * it }).let { n -> DoubleArray(3) { v[it] / n } }

    @Test fun `identical transforms do not differ`() {
        val t = ComparableTransform.of(HeadingTransform(37.0, p(1.0, 2.0, 3.0)))
        val d = TransformComparison.compare(t, t, pts)
        assertEquals(0.0, d.rotationAngleDeg, 0.0)
        assertNull(d.rotationAxis())
        assertEquals(0.0, d.maxDisplacementM, 0.0)
        assertEquals(1.0, d.scaleRatio, 0.0)
        assertEquals(0.0, d.headingDifferenceDeg!!, 0.0)
    }

    @Test fun `heading differences wrap and follow the clockwise convention`() {
        val a = ComparableTransform.of(HeadingTransform(359.0, origin))
        val b = ComparableTransform.of(HeadingTransform(1.0, origin))
        val d = TransformComparison.compare(a, b, listOf(p(0.0, 100.0)))
        assertEquals(2.0, d.headingDifferenceDeg!!, 1e-12)
        assertEquals(2.0, d.rotationAngleDeg, 1e-12)
        // A clockwise heading increase is a negative right-handed rotation about up.
        assertArrayEquals(doubleArrayOf(0.0, 0.0, -1.0), d.rotationAxis(), 1e-12)
        // A point 100 m north moves along a chord 2·100·sin(1°).
        assertEquals(200 * sin(Math.toRadians(1.0)), d.maxDisplacementM, 1e-10)
        assertEquals(-2.0, TransformComparison.compare(b, a, pts).headingDifferenceDeg!!, 1e-12)
    }

    @Test fun `wrap maps to the half-open interval`() {
        assertEquals(180.0, TransformComparison.wrap(180.0), 0.0)
        assertEquals(180.0, TransformComparison.wrap(-180.0), 0.0)
        assertEquals(180.0, TransformComparison.wrap(540.0), 0.0)
        assertEquals(170.0, TransformComparison.wrap(-190.0), 0.0)
        assertEquals(-10.0, TransformComparison.wrap(350.0), 0.0)
        assertEquals(1e-15, TransformComparison.wrap(1e-15), 0.0)
        assertThrows(IllegalArgumentException::class.java) { TransformComparison.wrap(Double.NaN) }
    }

    @Test fun `relative rotation angle and axis are recovered for arbitrary axes including tiny and half turns`() {
        val random = Random(1204)
        val angles = listOf(1e-9, 1e-6, 0.001, 1.0, 45.0, 90.0, 135.0, 179.0, 179.9999, 180.0)
        for (deg in angles) repeat(8) {
            val base = RigidTransform3D(axisAngle(unit(DoubleArray(3) { random.nextDouble(-1.0, 1.0) }),
                random.nextDouble(0.0, 360.0)), p(random.nextDouble(-1e6, 1e6), random.nextDouble(-1e6, 1e6), 10.0))
            val u = unit(DoubleArray(3) { random.nextDouble(-1.0, 1.0) })
            val moved = RigidTransform3D(mul(axisAngle(u, deg), base.rotation()), base.translation)
            val d = TransformComparison.compare(ComparableTransform.of(base), ComparableTransform.of(moved), pts)
            // Orthonormality of the inputs holds to ~1e-15, so angles are reliable to about 1e-13 degrees.
            assertEquals("angle $deg", deg, d.rotationAngleDeg, 1e-12 + deg * 1e-12)
            assertNull(d.headingDifferenceDeg)
            if (deg >= 1e-6) {
                val axis = d.rotationAxis()!!
                // At exactly 180° the axis sign is not unique.
                val sign = if (deg == 180.0) (if (axis.zip(u.toList()).sumOf { (x, y) -> x * y } < 0) -1.0 else 1.0) else 1.0
                // The axis is vee(R − Rᵀ)/(2 sinθ): input roundoff of ~1e-16 per element gives an axis error of
                // ~1e-16/sinθ, so the tolerance scales with 1/sinθ (5.7e-8 at 1e-6°). Near 180° the R + I branch is used.
                val tol = if (deg >= 179.0) 1e-6 else 1e-15 / sin(Math.toRadians(deg)) + 1e-12
                for (k in 0..2) assertEquals("axis $deg", u[k], sign * axis[k], tol)
            }
        }
    }

    @Test fun `displacement of model points is origin independent`() {
        // B rotates A by 3° about up around pivot (100, 50); a point at distance r moves 2 r sin(1.5°).
        val pivot = p(100.0, 50.0)
        val a = HeadingTransform(10.0, p(7.0, -3.0, 2.0))
        val b = run {
            val r = Math.toRadians(-3.0)
            val c = cos(r); val s = sin(r)
            val pa = a.apply(pivot)
            // Rotate A's output about A(pivot) in the target frame (clockwise heading +3°).
            object { fun apply(q: CalibrationPoint): CalibrationPoint {
                val x = a.apply(q); val e = x.eastM - pa.eastM; val n = x.northM - pa.northM
                return p(pa.eastM + c * e - s * n, pa.northM + s * e + c * n, x.upM)
            } }
        }
        val candidate = HeadingTransform(13.0, run {
            val q = b.apply(origin); q
        })
        val points = listOf(pivot, p(110.0, 50.0), p(100.0, 80.0, 4.0))
        val d = TransformComparison.compare(ComparableTransform.of(a), ComparableTransform.of(candidate), points)
        assertEquals(3.0, d.headingDifferenceDeg!!, 1e-12)
        assertEquals(0.0, d.displacements[0].let { sqrt(it.eastM * it.eastM + it.northM * it.northM + it.upM * it.upM) }, 1e-9)
        assertEquals(2 * 10 * sin(Math.toRadians(1.5)), sqrt(d.displacements[1].let { it.eastM * it.eastM + it.northM * it.northM }), 1e-9)
        assertEquals(2, d.maxDisplacementIndex)
        assertEquals(2 * 30 * sin(Math.toRadians(1.5)), d.maxDisplacementM, 1e-9)
        assertEquals(0.0, d.displacements[2].upM, 1e-12)
    }

    @Test fun `scale and cross-kind comparisons`() {
        val r = axisAngle(doubleArrayOf(0.0, 0.0, -1.0), 30.0)
        val heading = ComparableTransform.of(HeadingTransform(30.0, p(5.0, 6.0, 7.0)))
        val rigid = ComparableTransform.of(RigidTransform3D(r, p(5.0, 6.0, 7.0)))
        val same = TransformComparison.compare(heading, rigid, pts)
        assertEquals(0.0, same.rotationAngleDeg, 1e-12)
        assertEquals(0.0, same.maxDisplacementM, 1e-12)
        assertNull(same.headingDifferenceDeg)

        val sim = ComparableTransform.of(SimilarityTransform3D(1.0002, r, p(0.0, 0.0), p(5.0, 6.0, 7.0)))
        val d = TransformComparison.compare(rigid, sim, listOf(p(0.0, 0.0), p(1000.0, 0.0)))
        assertEquals(1.0002, d.scaleRatio, 1e-15)
        assertEquals(200.0, d.scaleDifferencePpm, 1e-9)
        assertEquals(0.0, d.displacements[0].eastM, 1e-12)
        assertEquals(0.2, d.maxDisplacementM, 1e-9)
        assertEquals(0.2 / sqrt(2.0), d.rmsDisplacementM, 1e-9)
    }

    @Test fun `comparison needs points and copies its results`() {
        val t = ComparableTransform.of(HeadingTransform(1.0, origin))
        assertThrows(IllegalArgumentException::class.java) { TransformComparison.compare(t, t, emptyList()) }
        val d = TransformComparison.compare(t, ComparableTransform.of(HeadingTransform(2.0, origin)), pts)
        d.rotationAxis()!![2] = 5.0
        assertEquals(1.0, abs(d.rotationAxis()!![2]), 1e-12)
    }
}
