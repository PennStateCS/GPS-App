package io.github.pennstatecs.geokit.stats

import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.maxAbs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** WeightedLeastSquares against numpy.linalg.lstsq and scipy QR (fixture: stats/weighted_least_squares.txt). */
class WeightedLeastSquaresReferenceTest {
    private val ref = StatsReferenceVectors.load("weighted_least_squares.txt")

    private fun design(c: RefCase): Array<DoubleArray> {
        val n = c.scalar("cols").toInt(); val d = c.d("design")
        return Array(c.scalar("rows").toInt()) { i -> DoubleArray(n) { j -> d[i * n + j] } }
    }

    private fun fit(c: RefCase) = WeightedLeastSquares.solve(design(c), c.d("observations"), c.d("weights"))

    /** Forward error bound: relative accuracy degrades with the (column-equilibrated) condition number. */
    private fun tol(c: RefCase) = 1e-14 * c.scalar("condition") + 1e-13

    @Test fun `parameters, residuals, dof and weighted RMS match numpy`() {
        for (c in ref.cases.filterNot { it.rejects }) {
            val f = fit(c); val t = tol(c)
            val x = c.d("parameters")
            f.parameters().forEachIndexed { i, v -> close("$c x$i", x[i], v, rel = t, abs = t * maxAbs(x)) }
            val r = c.d("residuals"); val bScale = maxAbs(c.d("observations"))
            f.residuals().forEachIndexed { i, v -> close("$c r$i (observed − fitted)", r[i], v, rel = 0.0, abs = t * bScale + 1e-15) }
            assertEquals("$c dof", c.scalar("dof").toInt(), f.degreesOfFreedom)
            close("$c weighted RMS", c.scalar("weighted_rms"), f.weightedRms, rel = 1e-9, abs = t * bScale)
        }
    }

    @Test fun `absolute and residual-scaled parameter covariance match the reference`() {
        for (c in ref.cases.filterNot { it.rejects }) {
            val f = fit(c); val t = tol(c) * 10
            val known = c.d("known_cov")
            f.knownVarianceCovariance().forEachIndexed { i, v -> close("$c known[$i]", known[i], v, rel = t, abs = t * maxAbs(known)) }
            val est = c.dOrNull("estimated_cov")
            if (est == null) assertNull("$c: no redundancy", f.estimatedParameterCovariance())
            else f.estimatedParameterCovariance()!!.forEachIndexed { i, v -> close("$c estimated[$i]", est[i], v, rel = t, abs = t * maxAbs(est)) }
        }
    }

    @Test fun `rank-deficient systems are rejected`() {
        for (c in ref.cases.filter { it.rejects }) assertThrows("$c", IllegalArgumentException::class.java) { fit(c) }
    }

    @Test fun `invalid observations and insufficient observations are rejected`() {
        val a = arrayOf(doubleArrayOf(1.0), doubleArrayOf(1.0))
        assertThrows(IllegalArgumentException::class.java) { WeightedLeastSquares.solve(a, doubleArrayOf(1.0, Double.NaN), doubleArrayOf(1.0, 1.0)) }
        assertThrows(IllegalArgumentException::class.java) { WeightedLeastSquares.solve(a, doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, -1.0)) }
        assertThrows(IllegalArgumentException::class.java) { WeightedLeastSquares.solve(a, doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, Double.POSITIVE_INFINITY)) }
        assertThrows("fewer observations than parameters", IllegalArgumentException::class.java) {
            WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0, 2.0)), doubleArrayOf(1.0), doubleArrayOf(1.0))
        }
        assertThrows(IllegalArgumentException::class.java) { WeightedLeastSquares.solve(arrayOf(doubleArrayOf(0.0), doubleArrayOf(0.0)), doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, 1.0)) }
    }

    @Test fun `weights are relative for the solution and RMS, absolute only for knownVarianceCovariance`() {
        val c = ref.case("multi_parameter")
        val base = fit(c)
        val scaled = WeightedLeastSquares.solve(design(c), c.d("observations"), c.d("weights").map { it * 1e-100 }.toDoubleArray())
        base.parameters().zip(scaled.parameters()).forEach { (a, b) -> close("x", a, b, 1e-13) }
        close("rms", base.weightedRms, scaled.weightedRms, 1e-13)
        base.estimatedParameterCovariance()!!.zip(scaled.estimatedParameterCovariance()!!).forEach { (a, b) -> close("estimated", a, b, 1e-12) }
        base.knownVarianceCovariance().zip(scaled.knownVarianceCovariance()).forEach { (a, b) -> close("known ×1e100", a * 1e100, b, 1e-12) }
    }

    /** Regression (review 2026-11-28): the covariance used to be computed eagerly, so its overflow failed a valid fit. */
    @Test fun `an unrepresentable covariance does not fail a valid solution`() {
        val a = arrayOf(doubleArrayOf(1e-160), doubleArrayOf(2e-160), doubleArrayOf(3e-160))
        val f = WeightedLeastSquares.solve(a, doubleArrayOf(1.0, 2.0, 3.1), doubleArrayOf(1.0, 1.0, 1.0))
        close("x", (1.0 + 4.0 + 9.3) / 14e-160, f.parameters()[0], 1e-14)
        assertThrows(IllegalStateException::class.java) { f.knownVarianceCovariance() }
        assertThrows(IllegalStateException::class.java) { f.estimatedParameterCovariance() }
    }
}
