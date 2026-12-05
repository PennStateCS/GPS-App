package io.github.pennstatecs.geokit.stats

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.ln1p
import kotlin.math.pow

/**
 * SplitMix64 (Steele, Lea and Flood 2014): a small, fully specified generator, so a seed gives the same stream on every
 * JVM, Android release and library version (java.util.Random's algorithm is specified too, but Kotlin's Random is not).
 * For sampling only; not cryptographic.
 */
public class DeterministicRandom(seed: Long) {
    private var state = seed
    public fun nextLong(): Long {
        state += -0x61c8864680b583ebL
        var z = state
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }
    /** Uniform in [0, 1) with 53 random bits. */
    public fun nextDouble(): Double = (nextLong() ushr 11) * (1.0 / (1L shl 53))
    /** Uniform in [0, bound) without modulo bias (rejection on the top of the 63-bit range). */
    public fun nextInt(bound: Int): Int {
        require(bound > 0) { "Bound must be positive" }
        val limit = Long.MAX_VALUE - (Long.MAX_VALUE % bound + 1) % bound
        while (true) { val r = nextLong() ushr 1; if (r <= limit) return (r % bound).toInt() }
    }
}

/** How [Ransac] ranks candidate models. */
public enum class RansacScoring {
    /** Most inliers (|r| ≤ threshold) wins; ties go to the smaller sum of squared inlier residuals. Classic RANSAC. */
    INLIER_COUNT,
    /** Smallest Σ min(r², t²) (MSAC, Torr and Zisserman 2000): inliers are also ranked by how well they fit. */
    MSAC,
}

public enum class RansacTermination {
    /** The adaptive iteration bound for [RansacOptions.confidence] was reached. */
    CONFIDENCE_REACHED,
    /** Every minimal subset was tried (there were no more than [RansacOptions.maxIterations]). */
    EXHAUSTIVE,
    /** [RansacOptions.maxIterations] draws were made before the confidence bound was reached. */
    MAX_ITERATIONS,
    /** No minimal subset produced a model (degenerate data), or no model had [RansacOptions.minInliers] inliers. */
    NO_MODEL,
}

/** Options for [Ransac.run]. [threshold] is in the units of the residual function (for the geometric fits, metres). */
public class RansacOptions(
    public val threshold: Double,
    /** Probability that at least one all-inlier minimal sample is drawn, given the best inlier fraction found so far. */
    public val confidence: Double = 0.999,
    public val maxIterations: Int = 10_000,
    public val seed: Long = 0L,
    public val scoring: RansacScoring = RansacScoring.MSAC,
    /** A result with fewer inliers is reported as [RansacTermination.NO_MODEL]. Defaults to the sample size. */
    public val minInliers: Int = 0,
    /** Least-squares re-fits on the inlier set after the search (stops early when the inlier set stops changing). */
    public val refitRounds: Int = 10,
) {
    init {
        require(threshold.isFinite() && threshold > 0.0) { "Threshold must be finite and positive" }
        require(confidence > 0.0 && confidence < 1.0) { "Confidence must be in (0, 1)" }
        require(maxIterations >= 1) { "At least one iteration is required" }
        require(minInliers >= 0 && refitRounds >= 0) { "Counts must be non-negative" }
    }
}

/**
 * Outcome of [Ransac.run]. [model] is null exactly when [termination] is NO_MODEL. [inliers] are ascending indices with
 * |residual| ≤ threshold under the final model; [iterations] counts minimal samples drawn (degenerate draws included).
 * [requiredIterations] is the adaptive bound for the final inlier fraction (Long.MAX_VALUE when no inlier was found).
 */
public class RansacResult<M : Any> internal constructor(
    public val model: M?,
    inliers: IntArray,
    public val count: Int,
    public val iterations: Int,
    public val requiredIterations: Long,
    public val termination: RansacTermination,
    /** MSAC cost Σ min(r², t²) of the final model over all observations (NaN without a model). */
    public val cost: Double,
) {
    private val idx = inliers.copyOf()
    public fun inliers(): IntArray = idx.copyOf()
    public val inlierCount: Int get() = idx.size
    public val inlierFraction: Double get() = if (count == 0) 0.0 else idx.size.toDouble() / count
}

/**
 * Deterministic RANSAC (Fischler and Bolles 1981) with MSAC scoring and least-squares re-fitting of the inlier set.
 *
 * Determinism: samples come from [DeterministicRandom] seeded by [RansacOptions.seed]; ties are broken by the order the
 * candidates were drawn; when C(n, s) ≤ maxIterations every subset is enumerated in lexicographic order instead of
 * sampled, which is both deterministic and optimal over minimal models. Equal input and options therefore give
 * bit-identical results, provided the callbacks are themselves deterministic.
 *
 * The adaptive bound N = ⌈ln(1 − p) / ln(1 − wˢ)⌉ assumes inliers are independent and that any all-inlier sample
 * gives a model that finds them; near-degenerate inlier configurations can violate this, so the bound is a guide, not a
 * guarantee. A residual that is NaN counts as an outlier.
 */
public object Ransac {
    /**
     * @param count number of observations.
     * @param sampleSize minimal sample size s.
     * @param fitMinimal model from exactly s indices, or null if the sample is degenerate.
     * @param residual non-negative residual of observation i under a model.
     * @param refit least-squares model from an inlier index set (size ≥ s), or null; omit to skip re-fitting.
     */
    public fun <M : Any> run(
        count: Int,
        sampleSize: Int,
        options: RansacOptions,
        fitMinimal: (IntArray) -> M?,
        residual: (M, Int) -> Double,
        refit: ((IntArray) -> M?)? = null,
    ): RansacResult<M> {
        require(sampleSize >= 1) { "Sample size must be positive" }
        require(count >= sampleSize) { "Need at least $sampleSize observations, have $count" }
        val t2 = options.threshold * options.threshold
        val minInliers = maxOf(options.minInliers, sampleSize)

        var best: M? = null; var bestScore: Score? = null
        var required = Long.MAX_VALUE
        var iterations = 0
        val total = combinations(count, sampleSize, options.maxIterations.toLong())
        val exhaustive = total <= options.maxIterations
        val sample = IntArray(sampleSize) { it }
        val rng = DeterministicRandom(options.seed)
        val pool = IntArray(count) { it }

        while (iterations < options.maxIterations) {
            if (exhaustive) { if (iterations >= total) break } else if (iterations >= required) break
            if (exhaustive) { if (iterations > 0) nextCombination(sample, count) } else draw(rng, pool, sample)
            iterations++
            val m = fitMinimal(sample.copyOf()) ?: continue
            val s = score(m, count, residual, t2)
            if (bestScore == null || s.betterThan(bestScore, options.scoring)) {
                best = m; bestScore = s
                required = requiredIterations(s.inliers.toDouble() / count, sampleSize, options.confidence)
            }
        }

        if (best != null && refit != null) {
            var inl = inliers(best, count, residual, options.threshold)
            // Equal-score re-fits are accepted, so two inlier sets can alternate; stop at the first repeat so the result
            // does not depend on the parity of refitRounds.
            val seen = HashSet<List<Int>>().apply { add(inl.toList()) }
            for (round in 0 until options.refitRounds) {
                if (inl.size < sampleSize) break
                val m = refit(inl) ?: break
                val s = score(m, count, residual, t2)
                // Accept unless strictly worse: the re-fit uses all inliers, so at equal score it is the better estimate.
                if (s.betterThan(bestScore!!, options.scoring) || !bestScore.betterThan(s, options.scoring)) { best = m; bestScore = s } else break
                val next = inliers(best!!, count, residual, options.threshold)
                if (next.contentEquals(inl) || !seen.add(next.toList())) break
                inl = next
            }
        }

        val termination = when {
            best == null || bestScore!!.inliers < minInliers -> RansacTermination.NO_MODEL
            exhaustive -> RansacTermination.EXHAUSTIVE
            iterations >= required -> RansacTermination.CONFIDENCE_REACHED
            else -> RansacTermination.MAX_ITERATIONS
        }
        if (termination == RansacTermination.NO_MODEL) return RansacResult(null, IntArray(0), count, iterations, Long.MAX_VALUE, termination, Double.NaN)
        val inl = inliers(best!!, count, residual, options.threshold)
        return RansacResult(best, inl, count, iterations, requiredIterations(inl.size.toDouble() / count, sampleSize, options.confidence), termination, bestScore!!.msac)
    }

    /**
     * ⌈ln(1 − p) / ln(1 − wˢ)⌉ minimal samples for probability [confidence] of at least one all-inlier sample at
     * inlier fraction [inlierFraction]; 1 when w = 1, Long.MAX_VALUE when w = 0 or the bound overflows.
     */
    public fun requiredIterations(inlierFraction: Double, sampleSize: Int, confidence: Double): Long {
        require(inlierFraction in 0.0..1.0 && sampleSize >= 1 && confidence > 0.0 && confidence < 1.0) { "Invalid arguments" }
        if (inlierFraction >= 1.0) return 1
        val ws = inlierFraction.pow(sampleSize)
        if (ws <= 0.0) return Long.MAX_VALUE
        val n = ceil(ln(1 - confidence) / ln1p(-ws))   // ln1p keeps small wˢ accurate
        return if (n.isFinite() && n < 9.0e18) maxOf(1L, n.toLong()) else Long.MAX_VALUE
    }

    private class Score(val inliers: Int, val inlierSsq: Double, val msac: Double) {
        fun betterThan(o: Score, scoring: RansacScoring): Boolean = when (scoring) {
            RansacScoring.MSAC -> msac < o.msac
            RansacScoring.INLIER_COUNT -> inliers > o.inliers || (inliers == o.inliers && inlierSsq < o.inlierSsq)
        }
    }

    private fun <M : Any> score(m: M, n: Int, residual: (M, Int) -> Double, t2: Double): Score {
        var k = 0; var ssq = 0.0; var msac = 0.0
        for (i in 0 until n) {
            val r = residual(m, i); val r2 = r * r
            if (r2 <= t2) { k++; ssq += r2; msac += r2 } else msac += t2   // NaN fails the test and costs t²
        }
        return Score(k, ssq, msac)
    }

    private fun <M : Any> inliers(m: M, n: Int, residual: (M, Int) -> Double, t: Double): IntArray {
        val out = IntArray(n); var k = 0
        for (i in 0 until n) { val r = residual(m, i); if (r * r <= t * t) out[k++] = i }
        return out.copyOf(k)
    }

    /** s distinct indices by a partial Fisher–Yates shuffle of [pool] (the pool stays a permutation). */
    private fun draw(rng: DeterministicRandom, pool: IntArray, out: IntArray) {
        val n = pool.size
        for (k in out.indices) {
            val j = k + rng.nextInt(n - k)
            val tmp = pool[k]; pool[k] = pool[j]; pool[j] = tmp
            out[k] = pool[k]
        }
    }

    /** Next s-subset of 0 until n in lexicographic order (caller guarantees one exists). */
    private fun nextCombination(c: IntArray, n: Int) {
        val s = c.size
        var i = s - 1
        while (c[i] == n - s + i) i--
        c[i]++
        for (j in i + 1 until s) c[j] = c[j - 1] + 1
    }

    /** C(n, s), or cap + 1 when it exceeds [cap]. */
    internal fun combinations(n: Int, s: Int, cap: Long): Long {
        var c = 1L
        for (k in 1..s) {
            // c·(n − s + k)/k is exact at every step (it is C(n − s + k, k)); stop before it can overflow.
            val num = n - s + k
            if (c > (cap + 1) * k / num + 1) return cap + 1
            c = c * num / k
            if (c > cap) return cap + 1
        }
        return c
    }
}
