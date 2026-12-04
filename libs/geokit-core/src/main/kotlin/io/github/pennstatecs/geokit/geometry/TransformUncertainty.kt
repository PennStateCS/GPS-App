package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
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

    private fun propagate(t: SimilarityTransform3, c: DoubleArray, p: Vector3, cp: CartesianCovariance?, withScale: Boolean): CartesianCovariance {
        val n = if (withScale) 7 else 6
        require(c.size == n * n && c.all(Double::isFinite)) { "Expected a finite ${n}x$n covariance" }
        for (i in 0 until n) {
            require(c[i * n + i] >= 0.0) { "Negative parameter variance" }
            for (j in 0 until i) require(abs(c[i * n + j] - c[j * n + i]) <= 1e-12 * (abs(c[i * n + j]) + abs(c[j * n + i]))) {
                "Parameter covariance is not symmetric"
            }
        }
        val l = t.rotation.apply(p) * t.scale   // lever arm s·R·p
        // J (3×n): [−[l]× | I | l]
        val j = Array(3) { DoubleArray(n) }
        j[0][1] = l.z; j[0][2] = -l.y
        j[1][0] = -l.z; j[1][2] = l.x
        j[2][0] = l.y; j[2][1] = -l.x
        for (k in 0..2) j[k][3 + k] = 1.0
        if (withScale) { j[0][6] = l.x; j[1][6] = l.y; j[2][6] = l.z }
        val out = DoubleArray(9)
        for (a in 0..2) for (b in 0..2) {
            var s = 0.0
            for (u in 0 until n) for (v in 0 until n) s += j[a][u] * c[u * n + v] * j[b][v]
            out[a * 3 + b] = s
        }
        if (cp != null) {
            val m = t.rotation.matrixRowMajor().map { it * t.scale }.toDoubleArray()
            val pc = cp.transform(m).matrix()
            for (k in 0 until 9) out[k] += pc[k]
        }
        fun sym(a: Int, b: Int) = 0.5 * (out[a * 3 + b] + out[b * 3 + a])
        return CartesianCovariance(maxOf(0.0, out[0]), maxOf(0.0, out[4]), maxOf(0.0, out[8]), sym(0, 1), sym(0, 2), sym(1, 2))
    }
}
