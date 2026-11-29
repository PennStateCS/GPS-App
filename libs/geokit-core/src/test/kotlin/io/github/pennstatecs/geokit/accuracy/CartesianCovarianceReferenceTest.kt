package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.stats.RefCase
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.sym6
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** CartesianCovariance / SurveyUncertainty against numpy (fixture: stats/cartesian_covariance.txt). */
class CartesianCovarianceReferenceTest {
    private val ref = StatsReferenceVectors.load("cartesian_covariance.txt")

    private fun cov(v: DoubleArray) = CartesianCovariance(v[0], v[1], v[2], v[3], v[4], v[5])

    /** Element-wise, with an absolute tolerance relative to the largest variance (covariances mix magnitudes). */
    private fun assertSym(label: String, expected: DoubleArray, actual: CartesianCovariance, rel: Double) {
        val got = sym6(actual.matrix())
        val scale = maxOf(expected[0], expected[1], expected[2], 1e-300)
        for (i in 0..5) close("$label[$i]", expected[i], got[i], rel = rel, abs = rel * scale)
    }

    private val rotations get() = ref.cases.filter { it.has("ecef_to_enu") }

    @Test fun `ECEF to ENU matches the geometric ENU basis`() {
        for (c in rotations) assertSym("$c", c.d("ecef_to_enu"), cov(c.d("input")).ecefToEnu(c.scalar("lat"), c.scalar("lon")), 1e-13)
    }

    @Test fun `ENU to ECEF is the transpose rotation and round trips`() {
        for (c in rotations) {
            val lat = c.scalar("lat"); val lon = c.scalar("lon")
            assertSym("$c inverse", c.d("enu_to_ecef_of_input"), cov(c.d("input")).enuToEcef(lat, lon), 1e-13)
            assertSym("$c round trip", c.d("input"), cov(c.d("input")).ecefToEnu(lat, lon).enuToEcef(lat, lon), 1e-12)
        }
    }

    @Test fun `rigid rotation preserves trace and Frobenius norm`() {
        for (c in rotations) {
            val a = cov(c.d("input")); val b = a.ecefToEnu(c.scalar("lat"), c.scalar("lon"))
            val tr = a.xx + a.yy + a.zz
            close("$c trace", tr, b.xx + b.yy + b.zz, rel = 1e-13)
            fun fro(m: DoubleArray) = m.sumOf { it * it }
            close("$c frobenius", fro(a.matrix()), fro(b.matrix()), rel = 1e-12)
        }
    }

    @Test fun `horizontal marginal of the ENU covariance`() {
        for (c in rotations) {
            val h = cov(c.d("input")).ecefToEnu(c.scalar("lat"), c.scalar("lon")).horizontal()
            val e = c.d("horizontal_of_enu"); val s = maxOf(e[0], e[1], 1e-300)
            close("$c ee", e[0], h.eastVarianceM2, 1e-13, 1e-13 * s)
            close("$c nn", e[1], h.northVarianceM2, 1e-13, 1e-13 * s)
            close("$c en", e[2], h.eastNorthCovarianceM2, 1e-13, 1e-13 * s)
        }
    }

    @Test fun `general Jacobian propagation J C J^T`() {
        for (c in ref.cases.filter { it.has("jacobian") }) assertSym("$c", c.d("propagated"), cov(c.d("input")).transform(c.d("jacobian")), 1e-12)
    }

    @Test fun `symmetric matrix and singular inputs are accepted`() {
        for (c in rotations) {
            val m = cov(c.d("input")).matrix()
            assertArrayEquals(doubleArrayOf(m[1], m[2], m[5]), doubleArrayOf(m[3], m[6], m[7]), 0.0)
        }
    }

    @Test fun `independent addition and correlated difference`() {
        for (c in ref.cases.filter { it.has("difference") }) {
            val a = cov(c.d("a")); val b = cov(c.d("b"))
            assertSym("$c difference", c.d("difference"), SurveyUncertainty.difference(a, b, c.d("cross")), 1e-12)
            assertSym("$c independent", c.d("independent"), SurveyUncertainty.difference(a, b, null), 1e-14)
            assertSym("$c sum", c.d("independent"), SurveyUncertainty.independentSum(a, b), 1e-14)
        }
    }

    @Test fun `an invalid joint covariance never yields a difference`() {
        val bad: List<RefCase> = ref.cases.filter { it.name.startsWith("invalid_joint") }
        check(bad.size == 3)
        for (c in bad) assertThrows("$c", IllegalArgumentException::class.java) {
            SurveyUncertainty.difference(cov(c.d("a")), cov(c.d("b")), c.d("cross"))
        }
    }
}
