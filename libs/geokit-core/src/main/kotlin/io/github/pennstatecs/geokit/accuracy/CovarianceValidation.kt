package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.geometry.symmetricEigen
import kotlin.math.abs

/** Outcome of validating a candidate covariance matrix. Only [POSITIVE_DEFINITE] and [POSITIVE_SEMIDEFINITE] are valid. */
public enum class CovarianceStatus {
    /** Symmetric, every eigenvalue above the tolerance: full rank. */
    POSITIVE_DEFINITE,
    /** Symmetric, no eigenvalue below −tolerance, at least one within ±tolerance: rank deficient but valid. */
    POSITIVE_SEMIDEFINITE,
    /** At least one eigenvalue below −tolerance: not a covariance (no random vector has it). */
    INDEFINITE,
    /** Entries (i, j) and (j, i) differ by more than the tolerance. */
    NOT_SYMMETRIC,
    /** A NaN or infinite entry. */
    NON_FINITE,
    /** The array is not dimension × dimension. */
    WRONG_DIMENSION,
    /** The eigen-decomposition did not converge, so validity could not be established. */
    UNDETERMINED,
}

/**
 * Result of [CovarianceValidation.assess].
 *
 * - [eigenvalues] (ascending, in the matrix's units) are present once the matrix is symmetric and finite.
 * - [tolerance] is the absolute eigenvalue tolerance used: relative tolerance × largest |eigenvalue|.
 * - [rank] counts eigenvalues above [tolerance].
 * - [roundingNegative] is true when some eigenvalue lies in [−tolerance, 0): a rounding-level imperfection that is
 *   accepted, not a material violation. Callers that need an exactly PSD matrix should project or regularize it
 *   themselves; validation never changes the matrix.
 */
public class CovarianceAssessment internal constructor(
    public val status: CovarianceStatus,
    public val dimension: Int,
    eigenvalues: DoubleArray?,
    public val tolerance: Double?,
    public val rank: Int?,
    public val roundingNegative: Boolean,
    public val reason: String,
) {
    private val ev = eigenvalues?.copyOf()
    public fun eigenvalues(): DoubleArray? = ev?.copyOf()
    public val isValid: Boolean get() = status == CovarianceStatus.POSITIVE_DEFINITE || status == CovarianceStatus.POSITIVE_SEMIDEFINITE
    override fun toString(): String = "CovarianceAssessment($status, rank=$rank, $reason)"
}

/**
 * Validation of symmetric positive semidefinite (covariance) matrices by eigen-decomposition.
 *
 * Tolerances are relative to the matrix's own scale: symmetry within [relativeTolerance] × the largest |entry|, and
 * eigenvalues within [relativeTolerance] × the largest |eigenvalue| treated as zero. The default 10⁻¹² matches
 * [CartesianCovariance] and is about 4 500 machine epsilons: generous for rounding from products and rotations of
 * well-scaled matrices, far below any physically meaningful negative variance.
 *
 * A zero matrix is valid (rank 0). Rank-deficient matrices, such as the covariance of a parameter that was fixed or of a
 * planar network's unobservable direction, are valid. Matrices with materially negative eigenvalues are rejected; they
 * are never clamped into a valid-looking result.
 */
public object CovarianceValidation {
    public const val DEFAULT_RELATIVE_TOLERANCE: Double = 1e-12

    public fun assess(matrix: DoubleArray, dimension: Int, relativeTolerance: Double = DEFAULT_RELATIVE_TOLERANCE): CovarianceAssessment {
        require(dimension >= 1) { "Dimension must be positive" }
        require(relativeTolerance.isFinite() && relativeTolerance >= 0.0 && relativeTolerance < 1e-3) { "Relative tolerance must be in [0, 1e-3)" }
        val n = dimension
        if (matrix.size != n * n) {
            return CovarianceAssessment(CovarianceStatus.WRONG_DIMENSION, n, null, null, null, false,
                "Expected ${n * n} entries for ${n}x$n, got ${matrix.size}")
        }
        val bad = matrix.indexOfFirst { !it.isFinite() }
        if (bad >= 0) {
            return CovarianceAssessment(CovarianceStatus.NON_FINITE, n, null, null, null, false,
                "Entry (${bad / n}, ${bad % n}) is ${matrix[bad]}")
        }
        val maxAbs = matrix.maxOf { abs(it) }
        for (i in 0 until n) for (j in i + 1 until n) {
            val d = abs(matrix[i * n + j] - matrix[j * n + i])
            if (d > relativeTolerance * maxAbs) {
                return CovarianceAssessment(CovarianceStatus.NOT_SYMMETRIC, n, null, null, null, false,
                    "Entries ($i, $j) and ($j, $i) differ by $d")
            }
        }
        // Symmetrize the rounding-level asymmetry before decomposing (the decision above already accepted it).
        val sym = DoubleArray(n * n) { k -> 0.5 * (matrix[k] + matrix[(k % n) * n + k / n]) }
        val eig = symmetricEigen(sym, n)
        if (!eig.converged) {
            return CovarianceAssessment(CovarianceStatus.UNDETERMINED, n, eig.values, null, null, false,
                "Eigen-decomposition did not converge in ${eig.sweeps} sweeps")
        }
        val vals = eig.values
        val largest = vals.maxOf { abs(it) }
        val tol = relativeTolerance * largest
        val min = vals.first()
        if (min < -tol) {
            return CovarianceAssessment(CovarianceStatus.INDEFINITE, n, vals, tol, vals.count { it > tol }, false,
                "Eigenvalue $min is below −$tol")
        }
        val rank = vals.count { it > tol }
        val rounding = vals.any { it < 0.0 }
        val status = if (rank == n) CovarianceStatus.POSITIVE_DEFINITE else CovarianceStatus.POSITIVE_SEMIDEFINITE
        return CovarianceAssessment(status, n, vals, tol, rank, rounding,
            if (rank == n) "Positive definite" else "Positive semidefinite, rank $rank of $n")
    }

    /**
     * A valid covariance ([requireValid]) made exactly positive semidefinite: symmetrised, with eigenvalues in
     * [−tolerance, 0) (the rounding-level negatives [assess] accepts) set to zero. A material violation still throws.
     *
     * Use it before an ill-conditioned congruence J·C·Jᵀ: the inertia is preserved, but a rounding-level negative
     * eigenvalue is scaled by J, so it can come out far below the output's own rounding tolerance. Already-PSD input
     * comes back as its symmetrised copy.
     */
    public fun clampRoundingNegative(matrix: DoubleArray, dimension: Int, relativeTolerance: Double = DEFAULT_RELATIVE_TOLERANCE): DoubleArray {
        val a = requireValid(matrix, dimension, relativeTolerance)
        val n = dimension
        val sym = DoubleArray(n * n) { k -> 0.5 * (matrix[k] + matrix[(k % n) * n + k / n]) }
        if (!a.roundingNegative) return sym
        val e = symmetricEigen(sym, n)
        val out = DoubleArray(n * n)
        for (k in 0 until n) {
            val lam = e.values[k]; if (lam <= 0.0) continue
            val v = e.vectors[k]
            for (i in 0 until n) for (j in 0 until n) out[i * n + j] += lam * v[i] * v[j]
        }
        return out
    }

    /** As [assess], throwing [IllegalArgumentException] with the reason when the matrix is not a valid covariance. */
    public fun requireValid(matrix: DoubleArray, dimension: Int, relativeTolerance: Double = DEFAULT_RELATIVE_TOLERANCE): CovarianceAssessment {
        val a = assess(matrix, dimension, relativeTolerance)
        require(a.isValid) { "Invalid covariance (${a.status}): ${a.reason}" }
        return a
    }
}
