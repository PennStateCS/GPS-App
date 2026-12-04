package io.github.pennstatecs.geokit.stats

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RobustTerminationTest {
    private fun line(n: Int, seed: Int, outliers: Map<Int, Double> = emptyMap()): Pair<Array<DoubleArray>, DoubleArray> {
        val r = Random(seed)
        return Array(n) { doubleArrayOf(1.0, it.toDouble()) } to
            DoubleArray(n) { 1.0 + 0.3 * it + (r.nextDouble() - 0.5) * 0.01 + (outliers[it] ?: 0.0) }
    }

    @Test fun reportedArraysDescribeOneWeightedSolve() {
        val (a, y) = line(25, 1, mapOf(4 to 3.0, 20 to -2.0))
        val prior = DoubleArray(25) { 1.0 + it % 4 }
        for (loss in listOf(RobustLoss.Huber(), RobustLoss.Tukey())) {
            val fit = RobustLeastSquares.fit(a, y, prior, loss)
            assertEquals(RobustTermination.CONVERGED, fit.termination)
            assertTrue(fit.weightChange <= 1e-6)
            val w = fit.robustWeights()
            val keep = w.indices.filter { w[it] > 0.0 }
            val ref = WeightedLeastSquares.solve(Array(keep.size) { a[keep[it]] }, DoubleArray(keep.size) { y[keep[it]] },
                DoubleArray(keep.size) { prior[keep[it]] * w[keep[it]] }).parameters()
            assertArrayEquals(ref, fit.parameters(), 1e-12)
            val p = fit.parameters()
            assertArrayEquals(DoubleArray(25) { y[it] - p[0] - p[1] * it }, fit.residuals(), 1e-12)
            // Normal equations of the reweighted problem hold: Σ prior·w·r·aᵢ = 0 for each column.
            for (col in 0..1) assertEquals(0.0, (0 until 25).sumOf { prior[it] * w[it] * fit.residuals()[it] * a[it][col] }, 1e-10)
        }
    }

    @Test fun priorWeightScaleInvariance() {
        val (a, y) = line(20, 2, mapOf(7 to 1.0))
        val base = RobustLeastSquares.fit(a, y, DoubleArray(20) { 1.0 + it % 3 })
        for (k in doubleArrayOf(1e-200, 1e-8, 1e8, 1e200)) {
            val scaled = RobustLeastSquares.fit(a, y, DoubleArray(20) { (1.0 + it % 3) * k })
            assertArrayEquals(base.parameters(), scaled.parameters(), 1e-12)
            assertArrayEquals(base.robustWeights(), scaled.robustWeights(), 1e-9)
        }
    }

    @Test fun terminationReasons() {
        val (a, y) = line(20, 3, mapOf(5 to 2.0, 15 to 2.0))
        val limited = RobustLeastSquares.fit(a, y, loss = RobustLoss.Huber(), maxIterations = 1)
        assertEquals(RobustTermination.ITERATION_LIMIT, limited.termination); assertFalse(limited.converged)
        // Exact fit of most observations.
        val exact = DoubleArray(20) { 2.0 + 0.5 * it }.also { it[9] += 4.0 }
        val e = RobustLeastSquares.fit(a, exact, loss = RobustLoss.Tukey())
        assertEquals(RobustTermination.EXACT_FIT, e.termination); assertTrue(e.converged)
        assertEquals(listOf(9), e.downweighted()); assertEquals(0.5, e.parameters()[1], 1e-12)
        // All residuals zero from the start.
        assertEquals(RobustTermination.EXACT_FIT, RobustLeastSquares.fit(a, DoubleArray(20) { 1.0 + it }).termination)
        // Only rows 10 and 11 observe the second parameter, and they disagree wildly with each other and with the rest.
        // Tukey may drop them (rank deficient / insufficient) or keep them; either way the result must be consistent.
        val design = Array(12) { i -> if (i < 10) doubleArrayOf(1.0, 0.0) else doubleArrayOf(1.0, 1.0) }
        val obs = DoubleArray(12) { i -> if (i < 10) 1.0 + 0.001 * i else 500.0 + 300.0 * (i - 10) }
        val rd = RobustLeastSquares.fit(design, obs, loss = RobustLoss.Tukey())
        assertTrue(rd.termination == RobustTermination.RANK_DEFICIENT || rd.termination == RobustTermination.INSUFFICIENT_OBSERVATIONS ||
            rd.converged)
        // Whatever the outcome, the reported arrays are a consistent solve.
        val w = rd.robustWeights(); val p = rd.parameters()
        assertArrayEquals(DoubleArray(12) { obs[it] - p[0] - p[1] * design[it][1] }, rd.residuals(), 1e-9)
        assertTrue(w.count { it > 0 } >= 2)
    }

    @Test fun smallSamplesAndInvalidInputs() {
        // Three collinear observations fit exactly.
        val a = arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 1.0), doubleArrayOf(1.0, 2.0))
        val fit = RobustLeastSquares.fit(a, doubleArrayOf(0.0, 1.0, 2.0), loss = RobustLoss.Tukey())
        assertEquals(RobustTermination.EXACT_FIT, fit.termination)   // three collinear points: exact
        assertThrows(IllegalArgumentException::class.java) { RobustLeastSquares.fit(a, doubleArrayOf(0.0, Double.NaN, 1.0)) }
        assertThrows(IllegalArgumentException::class.java) { RobustLeastSquares.fit(a, doubleArrayOf(0.0, 1.0, 1.0), doubleArrayOf(1.0, 0.0, 1.0)) }
        assertThrows(IllegalArgumentException::class.java) { RobustLeastSquares.fit(a, doubleArrayOf(0.0, 1.0, 1.0), weightTolerance = 0.0) }
    }

    @Test fun huberLocationSatisfiesItsEstimatingEquation() {
        // Independent property: the Huber location μ solves Σ ψ((xᵢ − μ)/s) = 0 with ψ(u) = clamp(u, −k, k).
        val x = doubleArrayOf(9.8, 10.1, 10.0, 9.9, 10.2, 10.05, 13.0, 9.95, 10.15, 6.0)
        val fit = RobustLeastSquares.fit(Array(x.size) { doubleArrayOf(1.0) }, x, loss = RobustLoss.Huber(), relativeTolerance = 1e-14)
        val mu = fit.parameters()[0]; val s = fit.scale
        val psi = x.sumOf { ((it - mu) / s).coerceIn(-1.345, 1.345) }
        assertEquals(0.0, psi, 1e-5)
        assertTrue(abs(mu - 10.0) < 0.05)
    }

    @Test fun highLeverageOutlierIsNotHiddenByTheFit() {
        // A single far x-value with a wrong y pulls least squares toward it; its leverage is reported.
        val (a, y) = line(15, 4)
        val aa = a + arrayOf(doubleArrayOf(1.0, 100.0)); val yy = y + doubleArrayOf(1.0 + 0.3 * 100 + 5.0)
        val d = ResidualDiagnostics.of(aa, yy, DoubleArray(16) { 1.0 })
        assertTrue(d.leverage()[15] > 0.8)
    }
}
