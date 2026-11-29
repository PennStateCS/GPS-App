package io.github.pennstatecs.geokit.accuracy

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Symmetric 2-D covariance in a local east/north frame, in square metres.
 * Requires a finite, positive-semidefinite matrix; zero variance and rank-one matrices are allowed. The bound
 * |c| ≤ √a·√b allows a relative roundoff tolerance of 1e-12, so rank-one matrices produced by rotation are accepted.
 * This describes the supplied error model, not independently verified surveying accuracy.
 */
public class HorizontalCovariance(
    public val eastVarianceM2: Double,
    public val northVarianceM2: Double,
    public val eastNorthCovarianceM2: Double,
) {
    init {
        require(eastVarianceM2.isFinite() && eastVarianceM2 >= 0.0) { "Invalid east variance" }
        require(northVarianceM2.isFinite() && northVarianceM2 >= 0.0) { "Invalid north variance" }
        require(eastNorthCovarianceM2.isFinite()) { "Invalid east/north covariance" }
        val bound = sqrt(eastVarianceM2) * sqrt(northVarianceM2)
        require(abs(eastNorthCovarianceM2) <= bound * (1.0 + 1e-12)) { "Covariance must be positive semidefinite" }
    }

    /** Horizontal RMS (DRMS), not a confidence radius. */
    public fun radialRmsM(): Double = hypot(sqrt(eastVarianceM2), sqrt(northVarianceM2))

    /**
     * Ellipse for a bivariate normal error model, with [probability] strictly between 0 and 1.
     * The two-dimensional chi-square quantile is -2 ln(1-p). A singular covariance uses the
     * same two-dimensional scaling (conservative for rank one). A circular or zero ellipse has
     * no unique bearing. No independence or normality is inferred from the covariance itself.
     */
    public fun confidenceEllipse(probability: Double): HorizontalConfidenceEllipse {
        require(probability > 0.0 && probability < 1.0) { "Probability must be between zero and one" }
        val scale = max(eastVarianceM2, northVarianceM2)
        if (scale == 0.0) return HorizontalConfidenceEllipse(0.0, 0.0, null, probability)
        val e = eastVarianceM2 / scale
        val n = northVarianceM2 / scale
        val cross = eastNorthCovarianceM2 / scale
        val spread = hypot(e - n, 2.0 * cross)
        val major = (e + n + spread) / 2.0
        val bound = sqrt(eastVarianceM2) * sqrt(northVarianceM2)
        val rho = if (bound == 0.0) 0.0 else (eastNorthCovarianceM2 / bound).coerceIn(-1.0, 1.0)
        // determinant / major eigenvalue, without subtracting nearly equal eigenvalues or
        // multiplying the variances (which can overflow or underflow).
        val minorSigma = sqrt(min(eastVarianceM2, northVarianceM2)) *
            sqrt(((1.0 - rho) * (1.0 + rho)) / major)
        val factor = sqrt(-2.0 * ln1p(-probability))
        val bearing = if (spread == 0.0) null else {
            val fromEast = Math.toDegrees(0.5 * atan2(2.0 * cross, e - n))
            (90.0 - fromEast) % 180.0
        }
        val majorM = sqrt(scale) * sqrt(major) * factor
        return HorizontalConfidenceEllipse(majorM, min(majorM, minorSigma * factor), bearing, probability)
    }
}

/** Semi-axis lengths (metres) and major-axis bearing clockwise from north, modulo 180 degrees. */
public class HorizontalConfidenceEllipse(
    public val semiMajorM: Double,
    public val semiMinorM: Double,
    public val majorBearingDeg: Double?,
    public val probability: Double,
) {
    init {
        require(semiMajorM.isFinite() && semiMinorM.isFinite() && semiMinorM >= 0.0 && semiMajorM >= semiMinorM)
        require(majorBearingDeg == null || (majorBearingDeg >= 0.0 && majorBearingDeg < 180.0))
        require(probability > 0.0 && probability < 1.0)
    }
}
