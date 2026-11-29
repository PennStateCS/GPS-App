package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Linearised calibration covariance against Monte Carlo (fixture calibration/monte_carlo.txt: 20 000 realisations per
 * case refitted with the NumPy SVD reference; plus a GeoKit-refit Monte Carlo here).
 *
 * Sampling uncertainty: the relative standard error of a sample variance is √(2/(N−1)) (1.0 % at N = 20 000, 3.2 % at
 * N = 2 000); 95 % coverage has standard error √(0.95·0.05/N) (0.15 % at 20 000). Comparisons allow 5 standard errors,
 * so a failure indicates a model or implementation error, not sampling noise.
 */
class CalibrationMonteCarloTest {
    private val cases = CalibrationReferenceVectors.load("monte_carlo.txt")

    @Test fun `GeoKit's linearised covariance equals the reference's for every Monte Carlo design`() {
        for (c in cases) {
            val got = CalibrationDiagnostics.uncertainty(c.controls(), heading = true, absoluteWeights = true)!!.parameterCovariance()
            val want = c.d("predicted_cov")
            val scale = (0..3).maxOf { want[5 * it] }
            for (i in got.indices) close("$c [$i]", want[i], got[i], 1e-8, 1e-8 * scale)
            val pp = c.d("prediction_point")
            val pc = CalibrationDiagnostics.uncertainty(c.controls(), true, true)!!.propagated(CalibrationPoint(pp[0], pp[1], pp[2])).matrix()
            val wantP = c.d("predicted_point_cov")
            for (i in 0..8) close("$c point [$i]", wantP[i], pc[i], 1e-8, 1e-8 * maxOf(wantP[0], wantP[4], wantP[8]))
        }
    }

    @Test fun `empirical covariance and coverage support the first-order model where it applies`() {
        for (c in cases.filter { it.name in setOf("good_geometry", "unequal_noise") }) {
            val n = c.scalar("samples")
            val se = sqrt(2.0 / (n - 1))
            val p = c.d("predicted_cov"); val e = c.d("empirical_cov")
            for (k in 0..3) assertTrue("$c var $k ratio ${e[5 * k] / p[5 * k]}", abs(e[5 * k] / p[5 * k] - 1) <= 5 * se)
            val pp = c.d("predicted_point_cov"); val ep = c.d("empirical_point_cov")
            for (k in 0..2) assertTrue("$c point var $k", abs(ep[4 * k] / pp[4 * k] - 1) <= 5 * se)
            val cse = sqrt(0.95 * 0.05 / n)
            assertTrue("$c coverage ${c.scalar("coverage_95")}", abs(c.scalar("coverage_95") - 0.95) <= 5 * cse)
            assertTrue("$c point coverage", abs(c.scalar("point_coverage_95") - 0.95) <= 5 * cse)
            // Unbiased: empirical mean within 5 standard errors of the truth.
            val t = c.d("truth_translation"); val m = c.d("empirical_mean")
            for (k in 0..2) assertTrue("$c mean $k", abs(m[k] - t[k]) <= 5 * sqrt(p[5 * k] / n))
            assertTrue("$c heading mean", abs(m[3]) <= 5 * sqrt(p[15] / n))
        }
    }

    @Test fun `documented limits of the linearisation are visible in the Monte Carlo`() {
        // Origin-referenced translation 4.4e6 m from the controls: each variance is right, but the second-order heading
        // term over that lever arm breaks the joint 4-D confidence region. Point predictions near the network are fine.
        val big = cases.single { it.name == "large_offset" }
        val se = sqrt(2.0 / (big.scalar("samples") - 1))
        val p = big.d("predicted_cov"); val e = big.d("empirical_cov")
        for (k in 0..3) assertTrue("large offset var $k", abs(e[5 * k] / p[5 * k] - 1) <= 5 * se)
        assertTrue("joint coverage breaks down: ${big.scalar("coverage_95")}", big.scalar("coverage_95") < 0.6)
        assertTrue("point coverage holds", abs(big.scalar("point_coverage_95") - 0.95) < 0.01)
        // Weak geometry (0.4 m network, prediction 30 m away, σ = 5 cm): the prediction bends along an arc.
        val weak = cases.single { it.name == "weak_geometry" }
        assertTrue("weak point coverage breaks down: ${weak.scalar("point_coverage_95")}", weak.scalar("point_coverage_95") < 0.6)
    }

    @Test fun `a GeoKit-refit Monte Carlo agrees with GeoKit's predicted covariance`() {
        val c = cases.single { it.name == "good_geometry" }
        val truth = c.controls()
        val sig = c.d("sigmas")
        val predicted = CalibrationDiagnostics.uncertainty(truth, true, true)!!.parameterCovariance()
        val n = 2000
        val rnd = Random(20261131L)
        val samples = Array(n) {
            val noisy = truth.mapIndexed { i, p ->
                ControlPoint(p.id, p.source, CalibrationPoint(p.target.eastM + sig[i] * rnd.nextGaussian(),
                    p.target.northM + sig[i] * rnd.nextGaussian(), p.target.upM + sig[i] * rnd.nextGaussian()), p.weight)
            }
            val t = ControlPointCalibration.fitHeading(noisy).transform
            doubleArrayOf(t.translation.eastM, t.translation.northM, t.translation.upM,
                Math.toRadians(CalibrationReferenceVectors.angleDiffDeg(t.headingDeg, c.scalar("truth_heading_deg"))))
        }
        val se = sqrt(2.0 / (n - 1))
        for (k in 0..3) {
            val mean = samples.sumOf { it[k] } / n
            val variance = samples.sumOf { (it[k] - mean) * (it[k] - mean) } / (n - 1)
            assertTrue("param $k ratio ${variance / predicted[5 * k]}", abs(variance / predicted[5 * k] - 1) <= 5 * se)
        }
    }
}
