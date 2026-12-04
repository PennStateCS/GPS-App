package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

class TransformUncertaintyHardeningTest {
    private val t = SimilarityTransform3(1.0003, Rotation3.fromAxisAngle(Vector3(1.0, -2.0, 0.5), 0.8), Vector3(3.0, 4.0, -1.0))

    /** Perturbation model, independently of the Jacobian: R' = Exp(δθ)·R, t' = t + δt, s' = s(1 + δs). */
    private fun perturbed(p: Vector3, d: DoubleArray): Vector3 {
        val r = Rotation3.fromRotationVector(Vector3(d[0], d[1], d[2])) * t.rotation
        return r.apply(p) * (t.scale * (1 + d[6])) + t.translation + Vector3(d[3], d[4], d[5])
    }

    @Test fun jacobianMatchesCentralDifferences() {
        for (p in listOf(Vector3(1.0, 2.0, 3.0), Vector3(-400.0, 250.0, 10.0), Vector3.ZERO)) {
            val j = TransformUncertainty.jacobian(t, p, withScale = true)
            for (k in 0 until 7) {
                val h = 1e-6
                val plus = DoubleArray(7).also { it[k] = h }; val minus = DoubleArray(7).also { it[k] = -h }
                val fd = (perturbed(p, plus) - perturbed(p, minus)) * (1 / (2 * h))
                val scale = 1.0 + p.norm
                assertEquals("x/$k", fd.x, j[0][k], 1e-8 * scale)
                assertEquals("y/$k", fd.y, j[1][k], 1e-8 * scale)
                assertEquals("z/$k", fd.z, j[2][k], 1e-8 * scale)
            }
        }
    }

    @Test fun rejectsIndefiniteCovarianceWithPositiveDiagonal() {
        val c = DoubleArray(36).also { for (k in 0..5) it[k * 6 + k] = 1e-4; it[2 * 6 + 3] = 2e-4; it[3 * 6 + 2] = 2e-4 }
        val e = assertThrows(IllegalArgumentException::class.java) {
            TransformUncertainty.propagate(RigidTransform3.IDENTITY, c, Vector3(10.0, 0.0, 0.0))
        }
        assertTrue(e.message!!.contains("INDEFINITE"))
    }

    @Test fun acceptsRankDeficientCovariance() {
        // Scale fixed (zero variance) and yaw perfectly correlated with east translation.
        val c = DoubleArray(49)
        c[2 * 7 + 2] = 1e-6; c[3 * 7 + 3] = 1e-4; c[2 * 7 + 3] = 1e-5; c[3 * 7 + 2] = 1e-5
        c[4 * 7 + 4] = 1e-4; c[5 * 7 + 5] = 4e-4
        val cov = TransformUncertainty.propagate(t, c, Vector3(20.0, 5.0, 0.0))
        assertTrue(cov.xx > 0 && cov.yy > 0 && cov.zz > 0)
    }

    @Test fun leverArmGrowthAndCorrelatedRotationTranslation() {
        val c = DoubleArray(36).also { it[14] = 1e-8; it[21] = 1e-4; it[28] = 1e-4; it[35] = 1e-4 }
        val rigid = RigidTransform3(Rotation3.IDENTITY, Vector3.ZERO)
        var previous = 0.0
        for (d in doubleArrayOf(0.0, 10.0, 100.0, 1000.0)) {
            val v = TransformUncertainty.propagate(rigid, c, Vector3(d, 0.0, 0.0)).yy
            assertEquals(1e-4 + 1e-8 * d * d, v, 1e-15 * (1 + d * d))
            assertTrue(v >= previous); previous = v
        }
        // Yaw and north translation anti-correlated so that, at 100 m east, the errors cancel exactly.
        // y' = δt_y + 100 δθ_z: Var = σt² + 1e4 σθ² + 2·100·cov. With σθ = 1e-4, σt = 1e-2, cov = −1e-6: Var = 0.
        val cc = DoubleArray(36).also { it[14] = 1e-8; it[28] = 1e-4; it[2 * 6 + 4] = -1e-6; it[4 * 6 + 2] = -1e-6; it[21] = 1e-4; it[35] = 1e-4 }
        assertEquals(0.0, TransformUncertainty.propagate(rigid, cc, Vector3(100.0, 0.0, 0.0)).yy, 1e-16)
        assertEquals(4e-4, TransformUncertainty.propagate(rigid, cc, Vector3(-100.0, 0.0, 0.0)).yy, 1e-16)
    }

    @Test fun magnitudesAndZeroCovariance() {
        val zero = TransformUncertainty.propagate(t, DoubleArray(49), Vector3(5.0, 5.0, 5.0))
        assertEquals(0.0, zero.xx, 0.0); assertEquals(0.0, zero.zz, 0.0)
        for (s in doubleArrayOf(1e-30, 1.0, 1e30)) {
            val c = DoubleArray(36) { if (it % 7 == 0) s else 0.0 }
            val cov = TransformUncertainty.propagate(RigidTransform3.IDENTITY, c, Vector3(3.0, 0.0, 0.0))
            assertEquals(s * 10.0, cov.yy, s * 1e-12)  // 1 (translation) + 9 (yaw lever arm)
        }
        val nan = DoubleArray(36).also { it[0] = Double.NaN }
        assertThrows(IllegalArgumentException::class.java) { TransformUncertainty.propagate(RigidTransform3.IDENTITY, nan, Vector3.X) }
        assertThrows(IllegalArgumentException::class.java) { TransformUncertainty.propagate(t, DoubleArray(36), Vector3.X) }
    }
}
