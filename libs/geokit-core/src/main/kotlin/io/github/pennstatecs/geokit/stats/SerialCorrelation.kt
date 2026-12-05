package io.github.pennstatecs.geokit.stats

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Serial-correlation statistics for an evenly sampled series (tracking residuals, repeated fixes). Correlated errors
 * make n samples worth fewer independent ones; the naive standard error σ/√n is then too small.
 */
public object SerialCorrelation {
    /**
     * Sample autocorrelation ρ(0..maxLag) with the biased (divide-by-n) autocovariance, which keeps the sequence
     * positive semi-definite. The mean is removed in two passes. A constant series has no defined correlation: null.
     */
    public fun autocorrelation(x: DoubleArray, maxLag: Int): DoubleArray? {
        val n = x.size
        require(n >= 2) { "At least two values are required" }
        require(maxLag in 0 until n) { "maxLag must be in 0 until ${n}" }
        require(x.all(Double::isFinite)) { "Values must be finite" }
        val d = centred(x)
        val c0 = d.sumOf { it * it }
        if (c0 == 0.0) return null
        return DoubleArray(maxLag + 1) { k -> var s = 0.0; for (t in k until n) s += d[t] * d[t - k]; s / c0 }
    }

    /**
     * Integrated autocorrelation time τ = 1 + 2 Σ ρ(k), estimated by Geyer's initial monotone sequence (Geyer 1992):
     * pairs Γₘ = ρ(2m) + ρ(2m+1) are summed while positive and forced non-increasing, which truncates the noisy tail
     * without a tuning constant. τ ≈ (1 + φ)/(1 − φ) for AR(1) with coefficient φ. Null for a constant series.
     * Assumes stationarity: remove a trend first (e.g. use regression residuals).
     */
    public fun integratedAutocorrelationTime(x: DoubleArray): Double? {
        val n = x.size
        require(n >= 4) { "At least four values are required" }
        val rho = autocorrelation(x, n - 1) ?: return null
        var sum = 0.0; var prev = Double.POSITIVE_INFINITY; var m = 0
        while (2 * m + 1 < n) {
            var g = rho[2 * m] + rho[2 * m + 1]
            if (g <= 0.0) break
            if (g > prev) g = prev
            sum += g; prev = g; m++
        }
        return maxOf(-1.0 + 2.0 * sum, 1.0 / n)   // τ > 0 always; τ < 1 (anticorrelation) is allowed
    }

    /** n / τ: the number of independent samples carrying the same information about the mean. Null for a constant series. */
    public fun effectiveSampleSize(x: DoubleArray): Double? = integratedAutocorrelationTime(x)?.let { x.size / it }

    /** Standard error of the mean allowing for serial correlation: √(s²·τ / n). Null for a constant series. */
    public fun meanStandardError(x: DoubleArray): Double? {
        val tau = integratedAutocorrelationTime(x) ?: return null
        val d = centred(x)
        return sqrt(d.sumOf { it * it } / (x.size - 1) * tau / x.size)
    }

    internal fun centred(x: DoubleArray): DoubleArray {
        val n = x.size
        val m0 = x.sum() / n
        val m = m0 + x.sumOf { it - m0 } / n
        return DoubleArray(n) { x[it] - m }
    }
}

/**
 * Circular block bootstrap (Politis and Romano 1992): resamples blocks of consecutive values, wrapping at the end, so
 * dependence within a block length is preserved and every value is equally likely to be drawn. Deterministic for a
 * given seed ([DeterministicRandom]).
 */
public object BlockBootstrap {
    /** A common default block length, ⌈n^(1/3)⌉ (optimal order for variance estimation; strongly correlated data need longer). */
    public fun defaultBlockLength(n: Int): Int = maxOf(1, ceil(n.toDouble().pow(1.0 / 3.0) - 1e-9).toInt())

    /** One circular-block resample of [x] (same length). */
    public fun resample(x: DoubleArray, blockLength: Int, rng: DeterministicRandom): DoubleArray {
        val n = x.size
        require(n >= 1 && blockLength in 1..n) { "Block length must be in 1..$n" }
        val out = DoubleArray(n); var k = 0
        while (k < n) { val s = rng.nextInt(n); var j = 0; while (j < blockLength && k < n) { out[k++] = x[(s + j) % n]; j++ } }
        return out
    }

    /** [replicates] values of [statistic] on circular-block resamples of [x]. */
    public fun replicate(x: DoubleArray, blockLength: Int, replicates: Int, seed: Long, statistic: (DoubleArray) -> Double): DoubleArray {
        require(replicates >= 1) { "At least one replicate is required" }
        val rng = DeterministicRandom(seed)
        return DoubleArray(replicates) { statistic(resample(x, blockLength, rng)) }
    }
}

/** Slope of a series with its uncertainty under three assumptions (see [CorrelatedTrend]). */
public class TrendEstimate internal constructor(
    public val slope: Double,
    public val intercept: Double,
    public val count: Int,
    /** OLS standard error assuming independent residuals. */
    public val naiveStandardError: Double,
    /** Newey–West (Bartlett kernel) heteroscedasticity-and-autocorrelation-consistent standard error. */
    public val neweyWestStandardError: Double,
    public val neweyWestLag: Int,
    /** Lag-1 autocorrelation of the OLS residuals (null when they are all zero). */
    public val residualLag1: Double?,
    /** Effective sample size of the residuals (Geyer); null when they are all zero. */
    public val residualEffectiveSize: Double?,
    /** Residual circular block bootstrap: standard deviation of the replicate slopes, and the percentile interval. */
    public val bootstrapStandardError: Double,
    public val bootstrapLower: Double,
    public val bootstrapUpper: Double,
    public val bootstrapBlockLength: Int,
    public val confidence: Double,
)

/**
 * Least-squares linear trend y = a + b·t with standard errors that allow for correlated residuals. Tracking drift
 * residuals are typically strongly positively correlated, so the naive OLS error understates the uncertainty of a
 * drift rate; the HAC and bootstrap errors are larger and more honest, but both still under-cover when the correlation
 * length is a large fraction of the record (they estimate it from the same short series). Times need not be even, but
 * the correlation estimators treat consecutive residuals as equally spaced.
 */
public object CorrelatedTrend {
    public fun fit(
        t: DoubleArray,
        y: DoubleArray,
        confidence: Double = 0.95,
        replicates: Int = 999,
        blockLength: Int? = null,
        seed: Long = 0L,
    ): TrendEstimate {
        val n = t.size
        require(n == y.size) { "Time and value arrays differ in length" }
        require(n >= 4) { "At least four values are required" }
        require(t.all(Double::isFinite) && y.all(Double::isFinite)) { "Values must be finite" }
        require(confidence > 0.0 && confidence < 1.0) { "Confidence must be in (0, 1)" }
        val tc = SerialCorrelation.centred(t)
        val stt = tc.sumOf { it * it }
        require(stt > 0.0) { "Times must not all be equal" }
        val (a, b) = ols(t, tc, stt, y)
        val e = DoubleArray(n) { y[it] - (a + b * t[it]) }
        val s2 = e.sumOf { it * it } / (n - 2)
        val naive = sqrt(s2 / stt)

        // Newey and West (1987, 1994): L = ⌊4 (n/100)^(2/9)⌋, weights 1 − l/(L+1).
        val lag = minOf(n - 1, floor(4.0 * (n / 100.0).pow(2.0 / 9.0)).toInt())
        val u = DoubleArray(n) { tc[it] * e[it] }
        var s = u.sumOf { it * it }
        for (l in 1..lag) { var c = 0.0; for (k in l until n) c += u[k] * u[k - l]; s += 2 * (1 - l / (lag + 1.0)) * c }
        // Small-sample factor n/(n − 2), as for HC1.
        val nw = sqrt(maxOf(s, 0.0) * n / (n - 2)) / stt

        val rho = SerialCorrelation.autocorrelation(e, 1)?.get(1)
        val ess = if (rho == null) null else SerialCorrelation.effectiveSampleSize(e)

        val block = blockLength ?: BlockBootstrap.defaultBlockLength(n)
        require(block in 1..n) { "Block length must be in 1..$n" }
        val fitted = DoubleArray(n) { a + b * t[it] }
        val rng = DeterministicRandom(seed)
        val slopes = DoubleArray(replicates) {
            val r = BlockBootstrap.resample(e, block, rng)
            val ys = DoubleArray(n) { k -> fitted[k] + r[k] }
            ols(t, tc, stt, ys).second
        }
        slopes.sort()
        val alpha = (1 - confidence) / 2
        val mean = slopes.average()
        val bse = sqrt(slopes.sumOf { (it - mean) * (it - mean) } / maxOf(1, replicates - 1))
        return TrendEstimate(b, a, n, naive, nw, lag, rho, ess, bse,
            RobustStatistics.quantile(slopes, alpha), RobustStatistics.quantile(slopes, 1 - alpha), block, confidence)
    }

    private fun ols(t: DoubleArray, tc: DoubleArray, stt: Double, y: DoubleArray): Pair<Double, Double> {
        val yc = SerialCorrelation.centred(y)
        var sty = 0.0; for (i in t.indices) sty += tc[i] * yc[i]
        val b = sty / stt
        val ym = y[0] - yc[0]; val tm = t[0] - tc[0]
        return (ym - b * tm) to b
    }
}
