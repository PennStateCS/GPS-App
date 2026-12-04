package io.github.pennstatecs.geokit.stats

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

class SerialCorrelationTest {
    private class Gauss(seed: Long) {
        val r = DeterministicRandom(seed)
        fun next(): Double { val u = 1 - r.nextDouble(); val v = r.nextDouble(); return sqrt(-2 * ln(u)) * cos(2 * Math.PI * v) }
    }

    /** Stationary AR(1): x₀ ~ N(0, 1/(1−φ²)), xₜ = φxₜ₋₁ + εₜ. */
    private fun ar1(n: Int, phi: Double, g: Gauss): DoubleArray {
        val x = DoubleArray(n); x[0] = g.next() / sqrt(1 - phi * phi)
        for (t in 1 until n) x[t] = phi * x[t - 1] + g.next()
        return x
    }

    @Test fun autocorrelationOfAr1DecaysGeometrically() {
        val x = ar1(50_000, 0.8, Gauss(1))
        val rho = SerialCorrelation.autocorrelation(x, 5)!!
        assertEquals(1.0, rho[0], 0.0)
        // Bartlett: sd(ρ̂ₖ) ≈ √((1+φ²)/(1−φ²)/n) ≈ 0.0068 at φ = 0.8; 4σ bound.
        for (k in 1..5) assertEquals(0.8.pow(k), rho[k], 4 * sqrt((1 + 0.64) / (1 - 0.64) / 50_000) * k)
        assertNull(SerialCorrelation.autocorrelation(DoubleArray(10) { 3.0 }, 2))
    }

    @Test fun effectiveSampleSizeMatchesTheAr1Formula() {
        val n = 40_000
        val iid = DoubleArray(n).also { val g = Gauss(2); for (i in it.indices) it[i] = g.next() }
        assertEquals(1.0, SerialCorrelation.integratedAutocorrelationTime(iid)!!, 0.1)
        for (phi in listOf(0.5, 0.9)) {
            val tau = SerialCorrelation.integratedAutocorrelationTime(ar1(n, phi, Gauss(3)))!!
            val exact = (1 + phi) / (1 - phi)
            // The estimator's relative sd is about √(2·(2M+1)/n) with window M ≈ a few τ: ~5–10 % here.
            assertEquals("phi $phi", exact, tau, 0.15 * exact)
        }
    }

    @Test fun meanStandardErrorCoversTheTrueMeanUnderCorrelation() {
        // 400 AR(1) series with φ = 0.7, n = 500: the naive σ/√n interval covers far less than 95 %; the τ-corrected one is close.
        val g = Gauss(4); var naive = 0; var corrected = 0
        repeat(400) {
            val x = ar1(500, 0.7, g); val m = x.average()
            val sd = sqrt(x.sumOf { (it - m) * (it - m) } / 499)
            if (abs(m) <= 1.96 * sd / sqrt(500.0)) naive++
            if (abs(m) <= 1.96 * SerialCorrelation.meanStandardError(x)!!) corrected++
        }
        println("SERIAL mean coverage naive=${naive / 400.0} corrected=${corrected / 400.0}")
        assertTrue(naive / 400.0 < 0.75); assertTrue(corrected / 400.0 > 0.88)
    }

    @Test fun blockBootstrapIsDeterministicAndWithUnitBlocksIsTheIidBootstrap() {
        val x = DoubleArray(200) { it.toDouble() }
        assertArrayEquals(BlockBootstrap.replicate(x, 5, 50, 7) { it.average() }, BlockBootstrap.replicate(x, 5, 50, 7) { it.average() }, 0.0)
        // Every resample value comes from x and runs of a block are consecutive modulo n.
        val r = BlockBootstrap.resample(x, 10, DeterministicRandom(1))
        for (k in 0 until 200 step 10) for (j in 1 until 10) assertEquals((r[k] + j) % 200, r[k + j], 0.0)
        // Block length 1: the variance of the bootstrap mean is (1/n)·(population variance) = (n²−1)/12/n.
        val means = BlockBootstrap.replicate(x, 1, 4000, 3) { it.average() }
        val mm = means.average(); val v = means.sumOf { (it - mm) * (it - mm) } / 3999
        val expected = (200.0 * 200 - 1) / 12 / 200
        assertEquals(expected, v, 0.1 * expected)   // 4000 replicates: relative sd of a variance ≈ √(2/4000) ≈ 2.2 %
        assertEquals(6, BlockBootstrap.defaultBlockLength(200)); assertEquals(10, BlockBootstrap.defaultBlockLength(1000))
    }

    @Test fun trendIsExactForNoiselessDataAndErrorsAgreeForWhiteNoise() {
        val t = DoubleArray(100) { it * 0.1 + 1e5 }
        val exact = CorrelatedTrend.fit(t, DoubleArray(100) { 2.0 - 0.003 * t[it] }, replicates = 50)
        assertEquals(-0.003, exact.slope, 1e-12); assertEquals(0.0, exact.naiveStandardError, 1e-12)   // residuals are rounding-level, not zero, so lag-1 is still defined
        val g = Gauss(5); val tt = DoubleArray(2000) { it.toDouble() }
        val w = CorrelatedTrend.fit(tt, DoubleArray(2000) { 0.01 * it + g.next() }, replicates = 400)
        assertEquals(w.naiveStandardError, w.neweyWestStandardError, 0.15 * w.naiveStandardError)
        assertEquals(w.naiveStandardError, w.bootstrapStandardError, 0.15 * w.naiveStandardError)
        assertTrue(abs(w.residualLag1!!) < 0.1)
    }

    @Test fun driftRateCoverageUnderCorrelatedNoise() {
        // Constant drift 1 mm/s plus AR(1) noise (φ = 0.9, σ_ε = 1 mm) sampled at 10 Hz for 60 s: 300 trials.
        val g = Gauss(6); val n = 600; val t = DoubleArray(n) { it * 0.1 }; val trials = 300
        var naive = 0; var nw = 0; var boot = 0; var bootLong = 0
        repeat(trials) { k ->
            val e = ar1(n, 0.9, g)
            val y = DoubleArray(n) { 0.001 * t[it] + 0.001 * e[it] }
            val f = CorrelatedTrend.fit(t, y, replicates = 199, seed = k.toLong())
            val fl = CorrelatedTrend.fit(t, y, replicates = 199, blockLength = 40, seed = k.toLong())
            if (abs(f.slope - 0.001) <= 1.96 * f.naiveStandardError) naive++
            if (abs(f.slope - 0.001) <= 1.96 * f.neweyWestStandardError) nw++
            if (0.001 in f.bootstrapLower..f.bootstrapUpper) boot++
            if (0.001 in fl.bootstrapLower..fl.bootstrapUpper) bootLong++
        }
        println("SERIAL drift coverage (phi=0.9,n=600) naive=${naive.toDouble() / trials} neweyWest=${nw.toDouble() / trials} bootstrap(b=9)=${boot.toDouble() / trials} bootstrap(b=40)=${bootLong.toDouble() / trials}")
        // The naive interval is badly too narrow; the corrected ones are better but, as documented, still under-cover.
        assertTrue(naive.toDouble() / trials < 0.6)
        assertTrue(nw > naive && boot > naive && bootLong > boot)
    }
}
