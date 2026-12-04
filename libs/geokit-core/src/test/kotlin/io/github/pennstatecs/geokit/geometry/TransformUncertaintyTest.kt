package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.sqrt

class TransformUncertaintyTest {
    @Test fun yawUncertaintyGrowsWithLeverArm() {
        val sigmaYaw = 1e-3   // 1 mrad
        val c = DoubleArray(36).also { it[2 * 6 + 2] = sigmaYaw * sigmaYaw; for (k in 3..5) it[k * 6 + k] = 1e-6 }
        val t = RigidTransform3(Rotation3.about(Axis.Z, 0.4), Vector3(10.0, 20.0, 0.0))
        // A point 50 m from the rotation centre: 50 mm cross-track from yaw plus 1 mm translation in quadrature.
        val p = Vector3(50.0, 0.0, 0.0)
        val cov = TransformUncertainty.propagate(t, c, p)
        val horizontal = sqrt(cov.xx + cov.yy)
        assertEquals(sqrt(0.05 * 0.05 + 2e-6), horizontal, 1e-12)
        assertEquals(1e-6, cov.zz, 1e-18)
        // At the rotation centre only translation uncertainty remains.
        val centre = TransformUncertainty.propagate(t, c, Vector3.ZERO)
        assertEquals(1e-6, centre.xx, 1e-18); assertEquals(1e-6, centre.yy, 1e-18)
    }

    @Test fun matchesMonteCarloForCorrelatedSimilarityParameters() {
        val r = java.util.Random(17)
        // Parameter covariance A·Aᵀ with a fixed lower-triangular A (correlated rotation, translation and scale).
        val n = 7
        val a = Array(n) { i -> DoubleArray(n) { j -> if (j > i) 0.0 else if (i == j) 1.0 else 0.3 } }
        val scaleOf = doubleArrayOf(2e-4, 2e-4, 5e-4, 0.01, 0.01, 0.02, 5e-5)
        for (i in 0 until n) for (j in 0 until n) a[i][j] *= scaleOf[i]
        val c = DoubleArray(n * n) { k -> (0 until n).sumOf { a[k / n][it] * a[k % n][it] } }
        val t = SimilarityTransform3(1.0002, Rotation3.fromAxisAngle(Vector3(0.2, -0.3, 1.0), 1.1), Vector3(5.0, -3.0, 2.0))
        val p = Vector3(30.0, -12.0, 4.0)
        val pointCov = CartesianCovariance(1e-4, 2e-4, 4e-4, 2e-5, 0.0, -1e-5)
        val analytic = TransformUncertainty.propagate(t, c, p, pointCov)
        val pc = pointCov.matrix()
        // Cholesky of the point covariance for sampling.
        val l = Array(3) { DoubleArray(3) }
        for (i in 0..2) for (j in 0..i) {
            val s = pc[i * 3 + j] - (0 until j).sumOf { l[i][it] * l[j][it] }
            l[i][j] = if (i == j) sqrt(s) else s / l[j][j]
        }
        val samples = 200_000
        val base = t.applyPoint(p)
        val sum = DoubleArray(9)
        repeat(samples) {
            val z = DoubleArray(n) { r.nextGaussian() }
            val d = DoubleArray(n) { i -> (0 until n).sumOf { a[i][it] * z[it] } }
            val zp = DoubleArray(3) { r.nextGaussian() }
            val dp = Vector3((0..2).sumOf { l[0][it] * zp[it] }, (0..2).sumOf { l[1][it] * zp[it] }, (0..2).sumOf { l[2][it] * zp[it] })
            val rot = Rotation3.fromRotationVector(Vector3(d[0], d[1], d[2])) * t.rotation
            val q = rot.apply(p + dp) * (t.scale * (1 + d[6])) + t.translation + Vector3(d[3], d[4], d[5]) - base
            val v = doubleArrayOf(q.x, q.y, q.z)
            for (i in 0..2) for (j in 0..2) sum[i * 3 + j] += v[i] * v[j]
        }
        val mc = sum.map { it / samples }
        val an = analytic.matrix()
        for (k in 0 until 9) {
            val tol = 0.02 * sqrt(an[(k / 3) * 4] * an[(k % 3) * 4])
            assertEquals("element $k", an[k], mc[k], tol)
        }
    }

    @Test fun validation() {
        val t = RigidTransform3.IDENTITY
        assertThrows(IllegalArgumentException::class.java) { TransformUncertainty.propagate(t, DoubleArray(35), Vector3.X) }
        val asym = DoubleArray(36).also { it[1] = 1e-6 }
        assertThrows(IllegalArgumentException::class.java) { TransformUncertainty.propagate(t, asym, Vector3.X) }
        val neg = DoubleArray(36).also { it[0] = -1.0 }
        assertThrows(IllegalArgumentException::class.java) { TransformUncertainty.propagate(t, neg, Vector3.X) }
    }
}
