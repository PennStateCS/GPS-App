package io.github.pennstatecs.geokit.stats

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.sym6
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Online accumulators against batch numpy.cov / numpy.average (fixture: stats/running_statistics.txt).
 * These are repeatability statistics of the supplied samples; nothing here treats them as absolute accuracy or assumes
 * GNSS epochs are independent.
 */
class RunningStatisticsReferenceTest {
    private val ref = StatsReferenceVectors.load("running_statistics.txt")

    private fun rows(c: RefCase, width: Int): List<DoubleArray> = c.d("samples").toList().chunked(width).map { it.toDoubleArray() }

    /** Covariance elements compared against the largest variance (the off-diagonals mix magnitudes). */
    private fun assertCov(label: String, expected: DoubleArray, actual: DoubleArray, rel: Double) {
        val scale = maxOf(expected[0], expected[1], expected.getOrElse(2) { 0.0 })
        for (i in expected.indices) close("$label[$i]", expected[i], actual[i], rel = rel, abs = rel * scale)
    }

    private fun meanTol(mean: DoubleArray) = 1e-14 * StatsReferenceVectors.maxAbs(mean) + 1e-15

    @Test fun `running horizontal covariance matches batch numpy`() {
        for (c in ref.cases.filter { it.name.startsWith("h_") }) {
            val acc = RunningHorizontalCovariance()
            rows(c, 2).forEach { acc.push(it[0], it[1]) }
            val m = c.d("mean")
            close("$c mean e", m[0], acc.meanEastM()!!, 0.0, meanTol(m))
            close("$c mean n", m[1], acc.meanNorthM()!!, 0.0, meanTol(m))
            val h = acc.sampleCovariance()!!
            val got = doubleArrayOf(h.eastVarianceM2, h.northVarianceM2, h.eastNorthCovarianceM2)
            // Identical samples: the exact spread is 0 (GeoKit's shifted accumulation gives exactly 0; numpy's two-pass
            // mean leaves ~1e-28 of roundoff), so assert the exact value there.
            if (c.name == "h_identical") assertArrayEquals(DoubleArray(3), got, 0.0)
            // 4.5e5 / 4.4e6 m offsets with 1 cm spread: shifted accumulation keeps ~1e-12 relative agreement.
            else assertCov("$c", c.d("sample_cov"), got, 1e-12)
        }
    }

    @Test fun `running 3-D covariance matches batch numpy`() {
        for (c in ref.cases.filter { it.name.startsWith("c_") }) {
            val acc = RunningCartesianCovariance()
            rows(c, 3).forEach { acc.push(it[0], it[1], it[2]) }
            val m = c.d("mean")
            acc.meanM()!!.forEachIndexed { i, v -> close("$c mean[$i]", m[i], v, 0.0, meanTol(m)) }
            val got = sym6(acc.sampleCovariance()!!.matrix())
            if (c.name == "c_identical") assertArrayEquals(DoubleArray(6), got, 0.0)
            else assertCov("$c", c.d("sample_cov"), got, 1e-12)   // ECEF offsets ~5e6 m
        }
    }

    private fun weighted(c: RefCase): WeightedCartesianStatistics {
        val acc = WeightedCartesianStatistics()
        val w = c.d("weights")
        rows(c, 3).forEachIndexed { i, p -> acc.push(p[0], p[1], p[2], w[i]) }
        return acc
    }

    @Test fun `weighted mean, population and reliability covariance, effective sample size`() {
        for (c in ref.cases.filter { it.name.startsWith("w_") }) {
            val acc = weighted(c)
            val m = c.d("mean")
            acc.meanM()!!.forEachIndexed { i, v -> close("$c mean[$i]", m[i], v, 0.0, 1e-13 * StatsReferenceVectors.maxAbs(m) + 1e-15) }
            close("$c ess", c.scalar("ess"), acc.effectiveSampleSize()!!, rel = 1e-12)
            // Expected values are exact rational arithmetic (numpy's V1 − V2/V1 cancels for 1e12:1 weights).
            assertCov("$c population", c.d("population_cov"), sym6(acc.populationCovariance()!!.matrix()), 1e-12)
            val expected = c.dOrNull("sample_cov")
            if (expected == null) assertNull("$c", acc.sampleCovariance())
            else assertCov("$c sample", expected, sym6(acc.sampleCovariance()!!.matrix()), 1e-12)
        }
    }

    @Test fun `weights are scale invariant over 300 orders of magnitude`() {
        val base = weighted(ref.case("w_log_uniform"))
        for (name in listOf("w_scaled_down", "w_scaled_up")) {
            val s = weighted(ref.case(name))
            assertArrayEquals(name, base.meanM(), s.meanM(), 1e-12)
            close("$name ess", base.effectiveSampleSize()!!, s.effectiveSampleSize()!!, 1e-12)
            assertArrayEquals(name, base.sampleCovariance()!!.matrix(), s.sampleCovariance()!!.matrix(), 1e-15)
        }
    }

    @Test fun `identical measurements, insufficient samples and reset`() {
        val h = RunningHorizontalCovariance()
        assertNull(h.meanEastM()); assertNull(h.sampleCovariance())
        h.push(1.0, 2.0)
        assertEquals(1.0, h.meanEastM()!!, 0.0); assertNull("one sample: no spread", h.sampleCovariance())
        repeat(5) { h.push(1.0, 2.0) }
        val z = h.sampleCovariance()!!
        assertEquals(0.0, z.eastVarianceM2, 0.0); assertEquals(0.0, z.eastNorthCovarianceM2, 0.0)
        h.reset(); assertEquals(0L, h.count); assertNull(h.meanEastM())

        val c = RunningCartesianCovariance(); c.push(1.0, 2.0, 3.0)
        assertNull(c.sampleCovariance()); c.reset(); assertNull(c.meanM())

        val w = WeightedCartesianStatistics()
        assertNull(w.meanM()); assertNull(w.effectiveSampleSize())
        w.push(1.0, 2.0, 3.0, 5.0)
        assertEquals(1.0, w.effectiveSampleSize()!!, 0.0); assertNull(w.sampleCovariance())
        w.reset(); assertEquals(0L, w.count); assertNull(w.populationCovariance())
    }

    @Test fun `invalid inputs are rejected without partial mutation`() {
        val h = RunningHorizontalCovariance().apply { push(1.0, 2.0); push(3.0, 5.0) }
        val before = h.sampleCovariance()!!.let { doubleArrayOf(it.eastVarianceM2, it.northVarianceM2, it.eastNorthCovarianceM2) }
        for ((e, n) in listOf(Double.NaN to 0.0, 0.0 to Double.POSITIVE_INFINITY)) assertThrows(IllegalArgumentException::class.java) { h.push(e, n) }
        assertThrows(IllegalArgumentException::class.java) { h.push(1e308, -1e308) }   // accumulator overflow
        assertEquals(2L, h.count)
        assertArrayEquals(before, h.sampleCovariance()!!.let { doubleArrayOf(it.eastVarianceM2, it.northVarianceM2, it.eastNorthCovarianceM2) }, 0.0)

        val c = RunningCartesianCovariance().apply { push(1.0, 2.0, 3.0); push(2.0, 2.0, 2.0) }
        val cBefore = c.sampleCovariance()!!.matrix()
        assertThrows(IllegalArgumentException::class.java) { c.push(Double.NaN, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { c.push(1e308, -1e308, 1e308) }
        assertEquals(2L, c.count); assertArrayEquals(cBefore, c.sampleCovariance()!!.matrix(), 0.0)

        val w = WeightedCartesianStatistics().apply { push(1.0, 2.0, 3.0, 1.0); push(2.0, 2.0, 2.0, 2.0) }
        val wBefore = w.sampleCovariance()!!.matrix(); val essBefore = w.effectiveSampleSize()
        for (bad in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertThrows("$bad", IllegalArgumentException::class.java) { w.push(0.0, 0.0, 0.0, bad) }
        assertThrows(IllegalArgumentException::class.java) { w.push(Double.NaN, 0.0, 0.0, 1.0) }
        assertEquals(2L, w.count); assertArrayEquals(wBefore, w.sampleCovariance()!!.matrix(), 0.0); assertEquals(essBefore, w.effectiveSampleSize())
        // A weight ratio beyond the double range (1e-300 then 1e300) cannot be represented and is rejected unchanged.
        val u = WeightedCartesianStatistics().apply { push(1.0, 2.0, 3.0, 1e-300) }
        assertThrows("unrepresentable weight ratio", IllegalArgumentException::class.java) { u.push(0.0, 0.0, 0.0, 1e300) }
        assertEquals(1L, u.count); assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0), u.meanM(), 0.0)
    }

    @Test fun `extremely unequal weights are dominated by the heavy sample`() {
        val acc = weighted(ref.case("w_extreme_ratio"))
        close("ess ≈ 1", 1.0, acc.effectiveSampleSize()!!, rel = 1e-10)
        val first = rows(ref.case("w_extreme_ratio"), 3)[0]
        acc.meanM()!!.forEachIndexed { i, v -> close("mean[$i]", first[i], v, 0.0, 1e-10 * (1 + kotlin.math.abs(first[i]))) }
        CartesianCovariance(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)   // zero spread is a valid covariance
    }
}
