package io.github.pennstatecs.geokit.stats

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Robust location and scale summaries. All inputs must be finite; an empty input is rejected.
 *
 * These describe the spread of the values supplied. They are not accuracy statements: a small MAD from a handful of
 * residuals says the residuals agree, not that the coordinates are correct.
 */
public object RobustStatistics {
    /** Factor that makes the MAD a consistent estimator of σ for normally distributed data: 1 / Φ⁻¹(0.75). */
    public const val MAD_NORMAL_CONSISTENCY: Double = 1.482602218505602

    /** Median; the mean of the two middle values for an even count. */
    public fun median(values: DoubleArray): Double = quantile(values, 0.5)

    /**
     * Quantile with linear interpolation between order statistics (Hyndman–Fan type 7, the default of R and NumPy).
     * [p] is in [0, 1].
     */
    public fun quantile(values: DoubleArray, p: Double): Double {
        require(values.isNotEmpty()) { "No values" }
        require(values.all(Double::isFinite)) { "Values must be finite" }
        require(p in 0.0..1.0) { "Quantile must be in [0, 1]" }
        val s = values.sortedArray()
        val h = (s.size - 1) * p
        val lo = h.toInt()
        val hi = minOf(lo + 1, s.size - 1)
        // Interpolate as lo + f·(hi − lo) so equal neighbours return exactly that value.
        return s[lo] + (h - lo) * (s[hi] - s[lo])
    }

    /** Median absolute deviation from the median, in the units of the values (not scaled to σ). */
    public fun mad(values: DoubleArray): Double {
        val m = median(values)
        return median(DoubleArray(values.size) { abs(values[it] - m) })
    }

    /** MAD × [MAD_NORMAL_CONSISTENCY]: a robust estimate of σ under a normal model. */
    public fun madSigma(values: DoubleArray): Double = mad(values) * MAD_NORMAL_CONSISTENCY

    /**
     * Robust z-scores (xᵢ − median) / madSigma. Null when madSigma is zero (more than half the values are equal), in
     * which case no scale-free score exists.
     */
    public fun robustZScores(values: DoubleArray): DoubleArray? {
        val m = median(values)
        val s = madSigma(values)
        if (s == 0.0) return null
        return DoubleArray(values.size) { (values[it] - m) / s }
    }
}

/**
 * M-estimator weight functions w(u) of a standardized residual u = r / σ̂. Each returns a weight in [0, 1].
 *
 * The default tuning constants give 95 % asymptotic efficiency relative to least squares when the errors are
 * normal. They are conventions, not site-specific thresholds; callers that need different behaviour pass their own.
 */
public sealed class RobustLoss {
    public abstract val tuning: Double
    public abstract fun weight(u: Double): Double

    /** Huber: w = 1 for |u| ≤ k, else k / |u|. Convex, so IRLS has a unique solution. Default k = 1.345. */
    public class Huber(override val tuning: Double = 1.345) : RobustLoss() {
        init { require(tuning.isFinite() && tuning > 0.0) { "Tuning constant must be positive" } }
        override fun weight(u: Double): Double { val a = abs(u); return if (a <= tuning) 1.0 else tuning / a }
        override fun toString(): String = "Huber(k=$tuning)"
    }

    /**
     * Tukey biweight: w = (1 − (u / c)²)² for |u| < c, else 0. Redescending: gross outliers get zero weight. Not
     * convex, so the result depends on the starting point; [RobustLeastSquares] starts it from a Huber solution.
     * Default c = 4.685.
     */
    public class Tukey(override val tuning: Double = 4.685) : RobustLoss() {
        init { require(tuning.isFinite() && tuning > 0.0) { "Tuning constant must be positive" } }
        override fun weight(u: Double): Double {
            val t = u / tuning
            return if (abs(t) >= 1.0) 0.0 else (1 - t * t).let { it * it }
        }
        override fun toString(): String = "Tukey(c=$tuning)"
    }
}

/**
 * Result of an iteratively reweighted least-squares fit.
 *
 * - [parameters] and [residuals] (observed − fitted) are from the final weighted solve.
 * - [robustWeights] are the multipliers applied on top of the caller's prior weights, in [0, 1]. A weight of 0 means the
 *   observation was excluded from the final solve; it is still reported with its residual.
 * - [scale] is the robust σ̂ used to standardize residuals in the final iteration (MAD of √prior·r, normal-consistent).
 * - [converged] is false when the iteration limit was reached or the reweighted design became rank deficient; the
 *   last valid solution is returned either way.
 *
 * Downweighting is a diagnostic. It does not prove that an observation is wrong, and observations are never
 * removed from the caller's data.
 */
public class RobustFit internal constructor(
    parameters: DoubleArray,
    residuals: DoubleArray,
    robustWeights: DoubleArray,
    public val scale: Double,
    public val iterations: Int,
    public val converged: Boolean,
    public val loss: RobustLoss,
) {
    private val p = parameters.copyOf()
    private val r = residuals.copyOf()
    private val w = robustWeights.copyOf()
    public fun parameters(): DoubleArray = p.copyOf()
    public fun residuals(): DoubleArray = r.copyOf()
    public fun robustWeights(): DoubleArray = w.copyOf()

    /** Indices whose robust weight is below [threshold] (default 0.5), ordered by index. */
    public fun downweighted(threshold: Double = 0.5): List<Int> = w.indices.filter { w[it] < threshold }
}

/** Robust linear regression by IRLS on top of [WeightedLeastSquares]. */
public object RobustLeastSquares {
    /**
     * Fits `design · x ≈ observations` with prior relative [weights], reweighting by [loss].
     *
     * Tukey starts from a converged Huber fit because its objective is not convex. Iteration stops when no parameter
     * changes by more than [relativeTolerance] × (|parameter| + parameter scale). The robust scale is floored at
     * 10⁻¹² × the largest |√prior·r| of the starting fit, so an exact fit of most observations does not divide by zero.
     */
    public fun fit(
        design: Array<DoubleArray>,
        observations: DoubleArray,
        weights: DoubleArray = DoubleArray(observations.size) { 1.0 },
        loss: RobustLoss = RobustLoss.Huber(),
        maxIterations: Int = 50,
        relativeTolerance: Double = 1e-10,
    ): RobustFit {
        require(maxIterations >= 1) { "maxIterations must be at least 1" }
        require(relativeTolerance.isFinite() && relativeTolerance > 0.0)
        val start = if (loss is RobustLoss.Tukey) {
            fit(design, observations, weights, RobustLoss.Huber(), maxIterations, relativeTolerance)
        } else null
        val m = observations.size
        val base = WeightedLeastSquares.solve(design, observations, weights)
        val n = base.parameters().size
        var x = start?.parameters() ?: base.parameters()
        val sqrtPrior = DoubleArray(m) { sqrt(weights[it]) }
        fun residualsOf(p: DoubleArray) = DoubleArray(m) { i -> observations[i] - p.indices.sumOf { design[i][it] * p[it] } }
        var res = residualsOf(x)
        val floor = 1e-12 * (res.indices.maxOfOrNull { abs(res[it] * sqrtPrior[it]) } ?: 0.0)
        val paramScale = x.maxOf { abs(it) }
        var robust = DoubleArray(m) { 1.0 }
        var scale = 0.0
        var converged = false
        var iterations = 0
        while (iterations < maxIterations) {
            iterations++
            val scaled = DoubleArray(m) { res[it] * sqrtPrior[it] }
            scale = maxOf(RobustStatistics.madSigma(scaled), floor)
            if (scale == 0.0) { robust = DoubleArray(m) { 1.0 }; converged = true; break }  // exact fit
            val next = DoubleArray(m) { loss.weight(scaled[it] / scale) }
            val keep = (0 until m).filter { next[it] > 1e-12 }
            if (keep.size < n) break
            val solved = runCatching {
                WeightedLeastSquares.solve(
                    Array(keep.size) { design[keep[it]] },
                    DoubleArray(keep.size) { observations[keep[it]] },
                    DoubleArray(keep.size) { weights[keep[it]] * next[keep[it]] },
                )
            }.getOrNull() ?: break
            val nx = solved.parameters()
            robust = DoubleArray(m) { if (next[it] > 1e-12) next[it] else 0.0 }
            val delta = nx.indices.maxOf { abs(nx[it] - x[it]) / (abs(nx[it]) + paramScale + Double.MIN_VALUE) }
            x = nx
            res = residualsOf(x)
            if (delta <= relativeTolerance) { converged = true; break }
        }
        return RobustFit(x, res, robust, scale, iterations, converged, loss)
    }
}

/**
 * Residual diagnostics for an ordinary weighted least-squares fit: leverage, standardized and leave-one-out
 * residuals. These identify observations that the fit depends on or disagrees with; they do not classify
 * observations as blunders by themselves.
 */
public class ResidualDiagnostics internal constructor(
    leverage: DoubleArray,
    standardized: DoubleArray?,
    deleted: Array<Double?>,
    public val sigma0: Double?,
) {
    private val h = leverage.copyOf()
    private val s = standardized?.copyOf()
    private val d = deleted.copyOf()

    /** Hat-matrix diagonal hᵢᵢ in [0, 1]; Σ hᵢᵢ equals the number of parameters. Near 1 means the fit passes through it. */
    public fun leverage(): DoubleArray = h.copyOf()

    /**
     * Internally standardized residuals √wᵢ·rᵢ / (σ̂₀ √(1 − hᵢᵢ)); null with zero redundancy. An entry is NaN when
     * hᵢᵢ = 1 (the residual is zero by construction and carries no information), and all entries are 0 for an exact fit.
     */
    public fun standardizedResiduals(): DoubleArray? = s?.copyOf()

    /**
     * Leave-one-out prediction residuals rᵢ / (1 − hᵢᵢ): what the observation disagrees by when the fit is made without
     * it. Null entries mark observations the remaining data cannot predict (hᵢᵢ ≈ 1).
     */
    public fun leaveOneOutResiduals(): Array<Double?> = d.copyOf()

    public companion object {
        /** Diagnostics for `design · x ≈ observations` with relative [weights]. */
        public fun of(design: Array<DoubleArray>, observations: DoubleArray, weights: DoubleArray): ResidualDiagnostics {
            val fit = WeightedLeastSquares.solve(design, observations, weights)
            val m = observations.size
            val n = design[0].size
            val c = fit.knownVarianceCovariance()  // (Aᵀ W A)⁻¹ with W as given
            val h = DoubleArray(m) { i ->
                var q = 0.0
                for (a in 0 until n) for (b in 0 until n) q += design[i][a] * c[a * n + b] * design[i][b]
                (weights[i] * q).coerceIn(0.0, 1.0)
            }
            val r = fit.residuals()
            val dof = m - n
            val sigma0 = if (dof > 0) sqrt((0 until m).sumOf { weights[it] * r[it] * r[it] } / dof) else null
            val std = sigma0?.let { s0 ->
                DoubleArray(m) { i ->
                    val q = 1 - h[i]
                    if (q <= 1e-12) Double.NaN else if (s0 == 0.0) 0.0 else sqrt(weights[i]) * r[i] / (s0 * sqrt(q))
                }
            }
            val del = Array(m) { i -> (1 - h[i]).takeIf { it > 1e-12 }?.let { r[i] / it } }
            return ResidualDiagnostics(h, std, del, sigma0)
        }
    }
}
