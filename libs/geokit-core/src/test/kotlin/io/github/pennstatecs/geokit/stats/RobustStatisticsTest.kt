package io.github.pennstatecs.geokit.stats

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RobustStatisticsTest {
    @Test fun medianQuantileAndMadMatchHandComputedValues() {
        assertEquals(3.0, RobustStatistics.median(doubleArrayOf(5.0, 1.0, 3.0)), 0.0)
        assertEquals(2.5, RobustStatistics.median(doubleArrayOf(4.0, 1.0, 3.0, 2.0)), 0.0)
        // Type-7 quantiles of 1..10 (NumPy default): 25 % = 3.25, 90 % = 9.1.
        val ten = DoubleArray(10) { it + 1.0 }
        assertEquals(3.25, RobustStatistics.quantile(ten, 0.25), 1e-15)
        assertEquals(9.1, RobustStatistics.quantile(ten, 0.9), 1e-15)
        assertEquals(1.0, RobustStatistics.quantile(ten, 0.0), 0.0)
        assertEquals(10.0, RobustStatistics.quantile(ten, 1.0), 0.0)
        // {1, 1, 2, 2, 4, 6, 9}: median 2, deviations {1,1,0,0,2,4,7}, MAD 1.
        val v = doubleArrayOf(1.0, 1.0, 2.0, 2.0, 4.0, 6.0, 9.0)
        assertEquals(1.0, RobustStatistics.mad(v), 0.0)
        assertEquals(1.482602218505602, RobustStatistics.madSigma(v), 1e-15)
        assertNull(RobustStatistics.robustZScores(doubleArrayOf(2.0, 2.0, 2.0, 7.0)))
        assertThrows(IllegalArgumentException::class.java) { RobustStatistics.median(DoubleArray(0)) }
        assertThrows(IllegalArgumentException::class.java) { RobustStatistics.median(doubleArrayOf(1.0, Double.NaN)) }
        // Large-offset data keeps full precision (no subtraction of means).
        val big = doubleArrayOf(4_500_000.001, 4_500_000.002, 4_500_000.004)
        assertEquals(0.001, RobustStatistics.mad(big), 1e-9)
    }

    @Test fun madSigmaIsConsistentForNormalData() {
        val r = Random(3)
        val x = DoubleArray(200_000) { java.util.Random(r.nextLong()).nextGaussian() * 2.0 }
        assertEquals(2.0, RobustStatistics.madSigma(x), 0.02)
    }

    @Test fun weightFunctions() {
        val h = RobustLoss.Huber()
        assertEquals(1.0, h.weight(1.0), 0.0); assertEquals(1.345 / 3.0, h.weight(-3.0), 1e-15)
        val t = RobustLoss.Tukey()
        assertEquals(1.0, t.weight(0.0), 0.0); assertEquals(0.0, t.weight(4.685), 0.0); assertEquals(0.0, t.weight(-10.0), 0.0)
        assertEquals((1 - 0.25) * (1 - 0.25), RobustLoss.Tukey(2.0).weight(1.0), 1e-15)
        assertThrows(IllegalArgumentException::class.java) { RobustLoss.Huber(0.0) }
    }

    private fun lineData(outliers: Map<Int, Double>): Pair<Array<DoubleArray>, DoubleArray> {
        val r = Random(11)
        val design = Array(30) { doubleArrayOf(1.0, it.toDouble()) }
        val obs = DoubleArray(30) { 2.0 + 0.5 * it + (r.nextDouble() - 0.5) * 0.02 + (outliers[it] ?: 0.0) }
        return design to obs
    }

    @Test fun robustFitsResistOutliersThatPullLeastSquares() {
        val (a, y) = lineData(mapOf(5 to 8.0, 17 to -6.0, 29 to 12.0))
        val ls = WeightedLeastSquares.solve(a, y, DoubleArray(30) { 1.0 }).parameters()
        val lsError = abs(ls[0] - 2.0) + 10 * abs(ls[1] - 0.5)
        for (loss in listOf(RobustLoss.Huber(), RobustLoss.Tukey())) {
            val fit = RobustLeastSquares.fit(a, y, loss = loss)
            assertTrue("$loss converged", fit.converged)
            assertEquals("$loss intercept", 2.0, fit.parameters()[0], 0.02)
            assertEquals("$loss slope", 0.5, fit.parameters()[1], 0.002)
            val robustError = abs(fit.parameters()[0] - 2.0) + 10 * abs(fit.parameters()[1] - 0.5)
            assertTrue("$loss beats LS: $robustError vs $lsError", robustError * 10 < lsError)
            assertEquals("$loss flags exactly the outliers", listOf(5, 17, 29), fit.downweighted(0.2))
            assertEquals(30, fit.residuals().size)  // excluded observations keep their residuals
        }
        val tukey = RobustLeastSquares.fit(a, y, loss = RobustLoss.Tukey())
        assertEquals(0.0, tukey.robustWeights()[29], 0.0)
        assertEquals(12.0, tukey.residuals()[29], 0.05)
    }

    @Test fun cleanDataMatchesLeastSquaresAndExactFitsTerminate() {
        val (a, y) = lineData(emptyMap())
        val ls = WeightedLeastSquares.solve(a, y, DoubleArray(30) { 1.0 }).parameters()
        val tukey = RobustLeastSquares.fit(a, y, loss = RobustLoss.Tukey()).parameters()
        assertEquals(ls[1], tukey[1], 1e-4)
        val exact = DoubleArray(30) { 1.0 + 2.0 * it }.also { it[3] += 50.0 }
        val fit = RobustLeastSquares.fit(a, exact, loss = RobustLoss.Tukey())
        assertEquals(2.0, fit.parameters()[1], 1e-9)
        assertEquals(listOf(3), fit.downweighted())
        assertThrows(IllegalArgumentException::class.java) { RobustLeastSquares.fit(a, y, maxIterations = 0) }
    }

    @Test fun residualDiagnosticsMatchExplicitRefits() {
        val (a, y) = lineData(mapOf(12 to 0.5))
        val w = DoubleArray(30) { 1.0 + (it % 3) }
        val d = ResidualDiagnostics.of(a, y, w)
        assertEquals(2.0, d.leverage().sum(), 1e-12)
        for (i in listOf(0, 12, 29)) {
            val keep = (0 until 30).filter { it != i }
            val p = WeightedLeastSquares.solve(Array(29) { a[keep[it]] }, DoubleArray(29) { y[keep[it]] },
                DoubleArray(29) { w[keep[it]] }).parameters()
            assertEquals(y[i] - (p[0] + p[1] * i), d.leaveOneOutResiduals()[i]!!, 1e-10)
        }
        val std = d.standardizedResiduals()!!
        assertEquals(12, std.indices.maxByOrNull { abs(std[it]) })
        // A point that alone determines a parameter has leverage 1 and no leave-one-out residual.
        val ad = arrayOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0))
        val dd = ResidualDiagnostics.of(ad, doubleArrayOf(1.0, 1.1, 0.9, 5.0), DoubleArray(4) { 1.0 })
        assertEquals(1.0, dd.leverage()[3], 1e-12)
        assertNull(dd.leaveOneOutResiduals()[3])
        assertTrue(dd.standardizedResiduals()!![3].isNaN())
        assertFalse(dd.standardizedResiduals()!![0].isNaN())
        // No redundancy: no standardized residuals.
        assertNull(ResidualDiagnostics.of(arrayOf(doubleArrayOf(1.0)), doubleArrayOf(3.0), doubleArrayOf(1.0)).standardizedResiduals())
        assertArrayEquals(doubleArrayOf(1.0), ResidualDiagnostics.of(arrayOf(doubleArrayOf(1.0)), doubleArrayOf(3.0), doubleArrayOf(1.0)).leverage(), 1e-15)
    }
}
