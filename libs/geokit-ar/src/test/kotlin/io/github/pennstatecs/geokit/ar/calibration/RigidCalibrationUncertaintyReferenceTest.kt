package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.ulp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * RigidCalibrationUncertainty against independent references (fixtures rigid_uncertainty.txt,
 * rotation_observability.txt, rigid_monte_carlo.txt from tools/calibration/gen_rigid_uncertainty_vectors.py: weighted
 * Kabsch, Jacobian by finite differences through scipy Rotation, SciPy QR covariance, numpy eigh, Monte Carlo).
 *
 * Mixed-unit matrices are compared element-wise on the correlation scale √(Cᵢᵢ Cⱼⱼ).
 */
class RigidCalibrationUncertaintyReferenceTest {
    private val cases = CalibrationReferenceVectors.load("rigid_uncertainty.txt")
    private val observability = CalibrationReferenceVectors.load("rotation_observability.txt")
    private val mc = CalibrationReferenceVectors.load("rigid_monte_carlo.txt")

    private fun assertCov(label: String, want: DoubleArray, got: DoubleArray, n: Int, tol: Double) {
        for (i in 0 until n) for (j in 0 until n) {
            val scale = sqrt(abs(want[n * i + i] * want[n * j + j]))
            close("$label[$i,$j]", want[n * i + j], got[n * i + j], 0.0, tol * scale + 1e-300)
        }
    }

    private fun rmsResidual(c: CalCase): Double = RigidCalibration.fit(c.controls()).fitResiduals.spatialRmsM

    @Test fun `centred, origin and relative covariance match the QR reference`() {
        for (c in cases) {
            val u = RigidCalibrationDiagnostics.uncertainty(c.controls(), absoluteWeights = true)
            assertEquals(c.scalar("dof").toInt(), u.degreesOfFreedom)
            val cc = c.d("centroid")
            close("$c centroid E", cc[0], u.centroid.eastM, 0.0, 8 * ulp(c.magnitude))
            close("$c centroid U", cc[2], u.centroid.upM, 0.0, 8 * ulp(c.magnitude))
            // R̂ agrees with Kabsch to ~1e-15 (the rigid-fit reference test); the covariance depends smoothly on it.
            val tol = 1e-15 * c.scalar("condition").let { it * it } + 1e-10   // inverse normal matrix: ~κ²·eps
            assertCov("$c centred", c.d("centred_cov"), u.centredParameterCovariance(), 6, tol)
            // The reference origin transform is a 1e-6 finite difference: ~1e-9 relative.
            assertCov("$c origin", c.d("origin_cov"), u.parameterCovariance(), 6, tol + 1e-8)
            // σ̂₀² is computed from residuals that carry ~k·ulp(M) of roundoff.
            val rel = RigidCalibrationDiagnostics.uncertainty(c.controls(), absoluteWeights = false)
            val relTol = tol + 2 * 64 * ulp(c.magnitude) / rmsResidual(c)
            assertCov("$c relative", c.d("relative_cov"), rel.centredParameterCovariance(), 6, relTol)
        }
    }

    @Test fun `prediction covariance matches J C Jᵀ, with the source covariance rotated in`() {
        for (c in cases) {
            val u = RigidCalibrationDiagnostics.uncertainty(c.controls(), true)
            val pts = c.d("prediction_points"); val want = c.d("prediction"); val wantP = c.d("prediction_with_point")
            val pc = c.d("point_cov"); val sCov = CartesianCovariance(pc[0], pc[4], pc[8], pc[1], pc[2], pc[5])
            // Inverse normal matrix: ~κ²·eps. Plus GeoKit's R̂ differs from Kabsch by ~k·ulp(M)/(weakest lever arm)
            // (rigid reference test), which moves the weak-axis information by that much times spread / weak lever arm.
            val o = u.observability
            val weak = maxOf(o.weakestLeverArmM, 1e-300); val spread = sqrt(o.informationEigenvaluesM2()[0])
            val tol = 1e-15 * c.scalar("condition").let { it * it } + 1e-10 + 1024 * ulp(c.magnitude) / weak * spread / weak
            for (k in 0 until pts.size / 3) {
                val p = CalibrationPoint(pts[3 * k], pts[3 * k + 1], pts[3 * k + 2])
                assertCov("$c point $k", want.copyOfRange(9 * k, 9 * k + 9), u.propagated(p).matrix(), 3, tol)
                assertCov("$c point+source $k", wantP.copyOfRange(9 * k, 9 * k + 9), u.propagatedWithIndependentPoint(p, sCov).matrix(), 3, tol)
            }
        }
    }

    /** Calibrated position under the documented convention: exp([δθ]×) R̂ (p − c) + s. */
    private fun predict(u: RigidCalibrationUncertainty, p: CalibrationPoint, x: DoubleArray): DoubleArray {
        val r = u.transform.rotation(); val c = u.centroid
        val v = doubleArrayOf(p.eastM - c.eastM, p.northM - c.northM, p.upM - c.upM)
        val q = DoubleArray(3) { i -> (0..2).sumOf { r[3 * i + it] * v[it] } }
        val ang = sqrt(x[3] * x[3] + x[4] * x[4] + x[5] * x[5])
        val e = if (ang == 0.0) DoubleArray(9) { if (it % 4 == 0) 1.0 else 0.0 } else {
            val kx = x[3] / ang; val ky = x[4] / ang; val kz = x[5] / ang; val co = cos(ang); val si = sin(ang); val t = 1 - co
            doubleArrayOf(co + kx * kx * t, kx * ky * t - kz * si, kx * kz * t + ky * si, ky * kx * t + kz * si, co + ky * ky * t, ky * kz * t - kx * si,
                kz * kx * t - ky * si, kz * ky * t + kx * si, co + kz * kz * t)
        }
        return DoubleArray(3) { i -> (0..2).sumOf { e[3 * i + it] * q[it] } + x[i] }
    }

    @Test fun `prediction Jacobian agrees with numerical differentiation of the perturbation model`() {
        for (c in cases.take(9)) {
            val u = RigidCalibrationDiagnostics.uncertainty(c.controls(), true)
            val cc = u.centredParameterCovariance()
            for (off in listOf(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(70.0, -40.0, 15.0))) {
                val p = CalibrationPoint(u.centroid.eastM + off[0], u.centroid.northM + off[1], u.centroid.upM + off[2])
                val j = Array(3) { DoubleArray(6) }
                for (k in 0..5) {
                    val h = 1e-6
                    val a = predict(u, p, DoubleArray(6) { if (it == k) h else 0.0 }); val b = predict(u, p, DoubleArray(6) { if (it == k) -h else 0.0 })
                    for (i in 0..2) j[i][k] = (a[i] - b[i]) / (2 * h)
                }
                val want = DoubleArray(9) { idx -> (0..5).sumOf { k -> (0..5).sumOf { l -> j[idx / 3][k] * cc[6 * k + l] * j[idx % 3][l] } } }
                assertCov("$c numeric J", want, u.propagated(p).matrix(), 3, 1e-7)
            }
        }
    }

    @Test fun `centred prediction is exact where origin-based propagation cancels`() {
        val c = cases.single { it.name == "utm_offset" }
        val u = RigidCalibrationDiagnostics.uncertainty(c.controls(), true)
        val origin = u.parameterCovariance(); val r = u.transform.rotation()
        val want = c.d("prediction").copyOfRange(0, 9)                       // at the centroid
        val p = doubleArrayOf(u.centroid.eastM, u.centroid.northM, u.centroid.upM)
        val q = DoubleArray(3) { i -> (0..2).sumOf { r[3 * i + it] * p[it] } }
        val sk = skew(q)
        val j = Array(3) { i -> DoubleArray(6) { k -> if (k < 3) (if (i == k) 1.0 else 0.0) else -sk[3 * i + k - 3] } }
        val viaOrigin = DoubleArray(9) { idx -> (0..5).sumOf { k -> (0..5).sumOf { l -> j[idx / 3][k] * origin[6 * k + l] * j[idx % 3][l] } } }
        val centred = u.propagated(CalibrationPoint(p[0], p[1], p[2])).matrix()
        val errOrigin = abs(viaOrigin[0] - want[0]) / want[0]; val errCentred = abs(centred[0] - want[0]) / want[0]
        assertTrue("centred error $errCentred", errCentred < 1e-12)
        assertTrue("origin-based propagation loses precision at 4.4e6 m: $errOrigin", errOrigin > 1e3 * errCentred && errOrigin > 1e-10)
        // Where coordinates are small both forms agree.
        val small = cases.single { it.name == "arbitrary_rotation" }
        val us = RigidCalibrationDiagnostics.uncertainty(small.controls(), true)
        val o = us.parameterCovariance(); val rs = us.transform.rotation()
        val pt = doubleArrayOf(us.centroid.eastM + 30.0, us.centroid.northM, us.centroid.upM)
        val qs = DoubleArray(3) { i -> (0..2).sumOf { rs[3 * i + it] * pt[it] } }; val ss = skew(qs)
        val js = Array(3) { i -> DoubleArray(6) { k -> if (k < 3) (if (i == k) 1.0 else 0.0) else -ss[3 * i + k - 3] } }
        val vo = DoubleArray(9) { idx -> (0..5).sumOf { k -> (0..5).sumOf { l -> js[idx / 3][k] * o[6 * k + l] * js[idx % 3][l] } } }
        assertCov("small offsets: forms agree", vo, us.propagated(CalibrationPoint(pt[0], pt[1], pt[2])).matrix(), 3, 1e-10)
    }

    @Test fun `blocks, sigmas and cross-covariance are slices of the centred matrix`() {
        val u = RigidCalibrationDiagnostics.uncertainty(cases.single { it.name == "noisy_unequal_weights" }.controls(), true)
        val c = u.centredParameterCovariance()
        val t = u.centroidTranslationCovariance()
        assertEquals(c[0], t.xx, 0.0); assertEquals(c[14], t.zz, 0.0); assertEquals(c[1], t.xy, 0.0)
        val rot = u.rotationCovarianceRad2(); assertEquals(c[21], rot[0], 0.0); assertEquals(c[35], rot[8], 0.0)
        assertEquals(sqrt(c[28]), u.rotationSigmaRad()[1], 0.0)
        val x = u.translationRotationCovariance(); assertEquals(c[3], x[0], 0.0); assertEquals(c[6 * 2 + 5], x[8], 0.0)
        // Defensive copies.
        u.centredParameterCovariance()[0] = -1.0; u.parameterCovariance()[0] = -1.0; u.rotationCovarianceRad2()[0] = -1.0
        assertTrue(u.centredParameterCovariance()[0] > 0 && u.parameterCovariance()[0] > 0 && u.rotationCovarianceRad2()[0] > 0)
        u.observability.informationEigenvaluesM2()[0] = -1.0
        assertTrue(u.observability.informationEigenvaluesM2()[0] > 0)
    }

    @Test fun `relative covariance is weight-scale invariant and absolute scales inversely`() {
        for (c in cases.filter { it.name in setOf("noisy_unequal_weights", "planar", "large_network") }) {
            val k = 1e5
            val scaled = c.controls(c.d("w").map { it * k }.toDoubleArray())
            val a = RigidCalibrationDiagnostics.uncertainty(c.controls(), false).centredParameterCovariance()
            val b = RigidCalibrationDiagnostics.uncertainty(scaled, false).centredParameterCovariance()
            assertCov("$c relative", a, b, 6, 1e-9)
            val x = RigidCalibrationDiagnostics.uncertainty(c.controls(), true).centredParameterCovariance()
            val y = RigidCalibrationDiagnostics.uncertainty(scaled, true).centredParameterCovariance().map { it * k }.toDoubleArray()
            assertCov("$c absolute", x, y, 6, 1e-9)
        }
    }

    // --------------------------------------------------------------------------------------------- observability
    private fun checkObservability(label: String, o: RotationObservability, want: DoubleArray, axes: DoubleArray) {
        val ev = o.informationEigenvaluesM2()
        for (i in 0..2) close("$label λ$i", want[i], ev[i], 0.0, 1e-12 * maxOf(want[0], 1e-300) + 1e-300)
        fun rayleigh(u: DoubleArray) = (0..2).sumOf { k -> want[k] * (0..2).sumOf { u[it] * axes[3 * k + it] }.let { it * it } }
        for ((i, axis) in listOf(0 to o.strongestAxis(), 2 to o.weakestAxis())) {
            val gap = (0..2).filter { it != i }.minOf { abs(want[i] - want[it]) }
            if (want[0] == 0.0) { assertNull("$label axis $i", axis); continue }
            if (axis == null) {
                // Not unique: the library calls an eigenvalue repeated within 1e-9·λmax.
                assertTrue("$label axis $i withheld but gap $gap", gap <= 1.1e-9 * want[0]); continue
            }
            // Any returned axis is an eigenvector for that eigenvalue (Rayleigh quotient), unit length.
            close("$label |axis $i|", 1.0, sqrt(axis.sumOf { it * it }), 0.0, 1e-12)
            close("$label Rayleigh $i", want[i], rayleigh(axis), 0.0, 1e-9 * want[0])
            // Direction is resolvable (to ~eps/gap) only for a clear gap.
            if (gap > 1e-6 * want[0]) {
                val dot = (0..2).sumOf { axis[it] * axes[3 * i + it] }
                assertTrue("$label axis $i |dot| = $dot", abs(abs(dot) - 1) < 1e-9)
            }
        }
    }

    @Test fun `rotational information matches numpy eigh in the source frame`() {
        for (c in observability) {
            val o = RigidCalibrationDiagnostics.rotationObservability(c.controls())
            checkObservability("$c", o, c.d("information"), c.d("axes"))
            val want = c.d("information")
            when (c.name) {
                "collinear", "coincident", "negligible_weight_off_line" -> assertTrue("$c rank deficient", o.rankDeficient)
                "nearly_collinear" -> { assertTrue(!o.rankDeficient); assertTrue(o.relativeConditioning!! < 1e-6) }
                else -> assertTrue("$c observable", !o.rankDeficient)
            }
            if (want[0] > 0) close("$c weakest lever arm", sqrt(maxOf(want[2], 0.0)), o.weakestLeverArmM, 0.0, 1e-6 * sqrt(want[0]))
            else assertNull(o.relativeConditioning)
        }
    }

    @Test fun `fitted observability is reported in the target frame`() {
        for (c in cases) {
            val o = RigidCalibrationDiagnostics.uncertainty(c.controls(), true).observability
            checkObservability("$c", o, c.d("information"), c.d("axes"))
        }
    }

    @Test fun `degenerate rigid geometry is rejected`() {
        val col = observability.single { it.name == "collinear" }
        assertThrows(InsufficientControlGeometryException::class.java) { RigidCalibrationDiagnostics.uncertainty(col.controls(), true) }
        val one = observability.single { it.name == "coincident" }
        assertThrows(InsufficientControlGeometryException::class.java) { RigidCalibrationDiagnostics.uncertainty(one.controls(), true) }
    }

    // ------------------------------------------------------------------------------------------------ Monte Carlo
    @Test fun `GeoKit's covariance equals the Monte Carlo designs' analytical covariance`() {
        for (c in mc) {
            val u = RigidCalibrationDiagnostics.uncertainty(c.controls(), true)
            assertCov("$c", c.d("predicted_cov"), u.centredParameterCovariance(), 6, 1e-8)
            val p = c.d("prediction_point")
            assertCov("$c point", c.d("predicted_point_cov"), u.propagated(CalibrationPoint(p[0], p[1], p[2])).matrix(), 3, 1e-8)
        }
    }

    /**
     * N = 10 000: relative SE of a variance √(2/(N−1)) = 1.4 %, SE of a correlation ≤ 1/√N = 1 %, SE of 95 % coverage
     * √(0.95·0.05/N) = 0.22 %. Limits are 5 SE.
     */
    @Test fun `empirical covariance, cross-covariance and coverage support the first-order model`() {
        for (c in mc.filter { it.name != "weak_large_noise" }) {
            val n = c.scalar("samples"); val p = c.d("predicted_cov"); val e = c.d("empirical_cov")
            for (i in 0..5) assertTrue("$c var $i ${e[7 * i] / p[7 * i]}", abs(e[7 * i] / p[7 * i] - 1) <= 5 * sqrt(2 / (n - 1)))
            for (i in 0..5) for (j in i + 1..5) {
                val rp = p[6 * i + j] / sqrt(p[7 * i] * p[7 * j]); val re = e[6 * i + j] / sqrt(e[7 * i] * e[7 * j])
                assertTrue("$c corr $i,$j $re vs $rp", abs(re - rp) <= 5 / sqrt(n))
            }
            val m = c.d("empirical_mean")
            for (i in 0..5) assertTrue("$c mean $i", abs(m[i]) <= 5 * sqrt(p[7 * i] / n))
            val pp = c.d("predicted_point_cov"); val ep = c.d("empirical_point_cov")
            for (i in 0..2) assertTrue("$c point var $i", abs(ep[4 * i] / pp[4 * i] - 1) <= 5 * sqrt(2 / (n - 1)))
            val se = sqrt(0.95 * 0.05 / n)
            assertTrue("$c coverage", abs(c.scalar("coverage_95") - 0.95) <= 5 * se)
            assertTrue("$c point coverage", abs(c.scalar("point_coverage_95") - 0.95) <= 5 * se)
        }
        // Weak 0.5 m network, 5 cm noise, prediction 40 m away: the first-order point covariance fails badly.
        val weak = mc.single { it.name == "weak_large_noise" }
        assertTrue(weak.scalar("point_coverage_95") < 0.5)
        assertTrue(weak.d("empirical_point_cov")[0] / weak.d("predicted_point_cov")[0] > 10)
    }

    @Test fun `a GeoKit-refit Monte Carlo agrees with GeoKit's rotation covariance`() {
        val c = mc.single { it.name == "good_3d" }
        val truth = c.controls(); val sig = c.d("sigmas")
        val u = RigidCalibrationDiagnostics.uncertainty(truth, true)
        val r0 = u.transform.rotation()
        val n = 1000; val rnd = Random(20261203L)
        val rv = Array(n) {
            val noisy = truth.mapIndexed { i, p -> ControlPoint(p.id, p.source, CalibrationPoint(p.target.eastM + sig[i] * rnd.nextGaussian(),
                p.target.northM + sig[i] * rnd.nextGaussian(), p.target.upM + sig[i] * rnd.nextGaussian()), p.weight) }
            val r = RigidCalibration.fit(noisy).transform.rotation()
            // δR = R R₀ᵀ ≈ I + [δθ]× (left convention): δθ = (δR₃₂ − δR₂₃, δR₁₃ − δR₃₁, δR₂₁ − δR₁₂) / 2.
            val d = DoubleArray(9) { k -> (0..2).sumOf { r[3 * (k / 3) + it] * r0[3 * (k % 3) + it] } }
            doubleArrayOf((d[7] - d[5]) / 2, (d[2] - d[6]) / 2, (d[3] - d[1]) / 2)
        }
        val cov = u.rotationCovarianceRad2()
        for (k in 0..2) {
            val mean = rv.sumOf { it[k] } / n
            val v = rv.sumOf { (it[k] - mean) * (it[k] - mean) } / (n - 1)
            assertTrue("rotation var $k ratio ${v / cov[4 * k]}", abs(v / cov[4 * k] - 1) <= 5 * sqrt(2.0 / (n - 1)))
        }
    }
}
