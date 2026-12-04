package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.CovarianceValidation
import kotlin.math.abs

/**
 * First-order propagation of transform uncertainty to transformed points.
 *
 * Parameter convention (target frame, small perturbations):
 * - rotation: R_true = Exp(δθ)·R, with δθ a rotation vector in radians expressed in the TARGET frame;
 * - translation: t_true = t + δt, in target units (normally metres);
 * - scale (similarity only): s_true = s·(1 + δs), with δs a dimensionless ratio (1 ppm = 1e-6).
 *
 * The covariance is ordered (δθx, δθy, δθz, δtx, δty, δtz[, δs]), row-major, units rad², rad·m, m² (and ratio terms).
 * For p' = s·R·p + t the Jacobian is ∂p'/∂δθ = −[s·R·p]×, ∂p'/∂δt = I, ∂p'/∂δs = s·R·p.
 *
 * The lever arm s·R·p is measured from the transform's rotation centre, the source-frame origin. Rotation uncertainty
 * estimated about a control centroid is only valid with a transform expressed about that centroid: use
 * [RigidTransform3.rebased] first, or the propagated error grows with the distance to a far-away origin (for example
 * 4.5 × 10⁶ m for raw UTM northings) and is meaningless.
 *
 * First order only: valid while |δθ| ≪ 1 rad and |δs| ≪ 1. Correlation between the transform and the point is ignored
 * (they must come from independent data). The result is a precision statement under the model; it is not accuracy.
 *
 * The parameter covariance must be symmetric positive semidefinite ([CovarianceValidation], relative tolerance
 * 10⁻¹²). Rank-deficient covariances (for example, a fixed scale) are accepted; indefinite ones are rejected with
 * [IllegalArgumentException] rather than clamped. The point covariance is assumed independent of the transform
 * parameters; if both came from the same adjustment, their cross-covariance is ignored and the result is optimistic.
 */
public object TransformUncertainty {
    /**
     * Covariance (target frame, units²) of [transform] applied to [point], given the 6×6 [parameterCovariance] and an
     * optional independent [pointCovariance] in the source frame.
     */
    public fun propagate(transform: RigidTransform3, parameterCovariance: DoubleArray, point: Vector3,
                         pointCovariance: CartesianCovariance? = null): CartesianCovariance =
        propagate(SimilarityTransform3.of(transform), parameterCovariance, point, pointCovariance, withScale = false)

    /** As [propagate] for a similarity transform with a 7×7 covariance that includes δs. */
    public fun propagate(transform: SimilarityTransform3, parameterCovariance: DoubleArray, point: Vector3,
                         pointCovariance: CartesianCovariance? = null): CartesianCovariance =
        propagate(transform, parameterCovariance, point, pointCovariance, withScale = true)

    /**
     * The 3×n Jacobian ∂p′/∂(δθ, δt[, δs]) at [point] (row-major), exposed for diagnostics and verification.
     * n is 6, or 7 when [withScale].
     */
    internal fun jacobian(t: SimilarityTransform3, point: Vector3, withScale: Boolean): Array<DoubleArray> {
        val n = if (withScale) 7 else 6
        val l = t.rotation.apply(point) * t.scale   // lever arm s·R·p
        val j = Array(3) { DoubleArray(n) }
        // −[l]× applied to δθ equals δθ × l.
        j[0][1] = l.z; j[0][2] = -l.y
        j[1][0] = -l.z; j[1][2] = l.x
        j[2][0] = l.y; j[2][1] = -l.x
        for (k in 0..2) j[k][3 + k] = 1.0
        if (withScale) { j[0][6] = l.x; j[1][6] = l.y; j[2][6] = l.z }
        return j
    }

    private fun propagate(t: SimilarityTransform3, c: DoubleArray, p: Vector3, cp: CartesianCovariance?, withScale: Boolean): CartesianCovariance {
        val n = if (withScale) 7 else 6
        // Full symmetric positive semidefinite check (eigenvalues), not just symmetry and diagonal signs.
        CovarianceValidation.requireValid(c, n)
        val j = jacobian(t, p, withScale)
        // Scale the covariance so products cannot overflow; undo the scale at the end.
        val scale = c.maxOf { abs(it) }
        val out = DoubleArray(9)
        val mag = DoubleArray(9)
        if (scale > 0.0) {
            for (a in 0..2) for (b in 0..2) {
                var s = 0.0; var m = 0.0
                for (u in 0 until n) for (v in 0 until n) {
                    val term = j[a][u] * (c[u * n + v] / scale) * j[b][v]
                    s += term; m += abs(term)
                }
                out[a * 3 + b] = s * scale; mag[a * 3 + b] = m * scale
            }
        }
        require(out.all(Double::isFinite)) { "Propagated covariance overflows" }
        // A valid input can only produce rounding-level negative variances; anything larger is an internal error.
        for (k in intArrayOf(0, 4, 8)) {
            check(out[k] >= -1e-12 * mag[k]) { "Propagated variance ${out[k]} is materially negative" }
            if (out[k] < 0.0) out[k] = 0.0
        }
        var result = CartesianCovariance(out[0], out[4], out[8], sym(out, 0, 1), sym(out, 0, 2), sym(out, 1, 2))
        if (cp != null) {
            val m = t.rotation.matrixRowMajor().map { it * t.scale }.toDoubleArray()
            val pc = cp.transform(m)
            result = CartesianCovariance(result.xx + pc.xx, result.yy + pc.yy, result.zz + pc.zz,
                result.xy + pc.xy, result.xz + pc.xz, result.yz + pc.yz)
        }
        return result
    }

    private fun sym(o: DoubleArray, a: Int, b: Int) = 0.5 * (o[a * 3 + b] + o[b * 3 + a])
}
