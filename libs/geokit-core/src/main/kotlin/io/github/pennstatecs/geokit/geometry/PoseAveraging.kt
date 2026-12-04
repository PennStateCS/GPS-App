package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Spread of a set of poses about their mean.
 *
 * - [meanRotation] is the weighted chordal L2 mean (Markley et al., "Averaging Quaternions", JGCD 2007): the unit
 *   eigenvector of Σ wᵢ qᵢ qᵢᵀ with the largest eigenvalue. It is sign-invariant (q and −q are the same rotation).
 * - [rmsAngleRad] and [maxAngleRad] are geodesic angles of each rotation from the mean.
 * - [meanTranslation] is the weighted mean translation; [rmsTranslation] and [maxTranslation] are distances from it, in
 *   the caller's units (normally metres).
 * - [eigenGap] is (λ₁ − λ₂) / Σw. Near 0 means the mean rotation is ill defined (for example two rotations 180° apart
 *   with equal weight); callers should not rely on [meanRotation] then.
 *
 * These describe agreement among the samples (repeatability). They do not say how close the poses are to truth: a
 * tracker drifting smoothly can be highly self-consistent.
 */
public class PoseSpread internal constructor(
    public val meanRotation: Rotation3,
    public val rmsAngleRad: Double,
    public val maxAngleRad: Double,
    public val meanTranslation: Vector3?,
    public val rmsTranslation: Double?,
    public val maxTranslation: Double?,
    public val eigenGap: Double,
    public val count: Int,
)

public object PoseAveraging {
    /** Weighted mean rotation; weights must be positive and finite (default equal). */
    public fun meanRotation(rotations: List<Rotation3>, weights: DoubleArray? = null): Rotation3 =
        markley(rotations, weights).first

    /** Spread of rotations only. */
    public fun rotationSpread(rotations: List<Rotation3>, weights: DoubleArray? = null): PoseSpread =
        spread(rotations, null, weights)

    /** Spread of rigid poses: rotation and translation are summarized separately (no metric mixes metres and radians). */
    public fun poseSpread(poses: List<RigidTransform3>, weights: DoubleArray? = null): PoseSpread =
        spread(poses.map { it.rotation }, poses.map { it.translation }, weights)

    private fun spread(rotations: List<Rotation3>, translations: List<Vector3>?, weights: DoubleArray?): PoseSpread {
        val (mean, gap) = markley(rotations, weights)
        val w = (weights ?: DoubleArray(rotations.size) { 1.0 }).let { raw -> val k = raw.max(); DoubleArray(raw.size) { raw[it] / k } }
        val sw = w.sum()
        val angles = rotations.map { mean.angleTo(it) }
        val rmsA = sqrt(angles.indices.sumOf { w[it] * angles[it] * angles[it] } / sw)
        var mt: Vector3? = null; var rmsT: Double? = null; var maxT: Double? = null
        if (translations != null) {
            // Centre on the first sample before averaging so large coordinates keep precision.
            val ref = translations[0]
            var acc = Vector3.ZERO
            translations.forEachIndexed { i, t -> acc += (t - ref) * w[i] }
            val m = ref + acc * (1.0 / sw)
            val d = translations.map { (it - m).norm }
            val dMax = d.max()
            // Scaled by the largest distance so squares cannot overflow.
            rmsT = if (dMax == 0.0) 0.0 else dMax * sqrt(d.indices.sumOf { w[it] * (d[it] / dMax) * (d[it] / dMax) } / sw)
            mt = m; maxT = dMax
        }
        return PoseSpread(mean, rmsA, angles.maxOrNull()!!, mt, rmsT, maxT, gap, rotations.size)
    }

    private fun markley(rotations: List<Rotation3>, weights: DoubleArray?): Pair<Rotation3, Double> {
        require(rotations.isNotEmpty()) { "No rotations" }
        val raw = weights ?: DoubleArray(rotations.size) { 1.0 }
        require(raw.size == rotations.size && raw.all { it.isFinite() && it > 0.0 }) { "Weights must be positive and finite" }
        // Normalize by the largest weight: the mean is invariant to a common factor, and sums cannot overflow.
        val wMax = raw.max()
        val w = DoubleArray(raw.size) { raw[it] / wMax }
        val m = DoubleArray(16)
        rotations.forEachIndexed { i, r ->
            val q = doubleArrayOf(r.w, r.x, r.y, r.z)
            for (a in 0..3) for (b in 0..3) m[a * 4 + b] += w[i] * q[a] * q[b]
        }
        val eig = symmetricEigen(m, 4)
        check(eig.converged) { "Eigen-decomposition did not converge" }
        val vals = eig.values; val vecs = eig.vectors
        val top = vecs[3]
        val gap = (vals[3] - vals[2]) / w.sum()
        return Rotation3.fromQuaternion(top[0], top[1], top[2], top[3]) to gap
    }
}

/**
 * Exponential smoothing of a pose stream on SO(3) × R³ by geodesic interpolation (slerp and linear translation).
 *
 * Each update moves the estimate a fraction α of the way toward the new sample, with α = 1 − exp(−Δt / τ) for time
 * constant τ seconds. This introduces lag of about τ by design; it suppresses jitter, it does not remove drift.
 * A sample whose rotation differs from the estimate by more than [resetAngleRad], or whose translation differs by more
 * than [resetDistance], replaces the estimate instead (a tracking relocalization should not be smeared over τ).
 */
public class PoseSmoother(
    public val timeConstantS: Double,
    public val resetAngleRad: Double = Math.toRadians(10.0),
    public val resetDistance: Double = 0.5,
) {
    init {
        require(timeConstantS.isFinite() && timeConstantS > 0.0) { "Time constant must be positive" }
        require(resetAngleRad > 0.0 && resetDistance > 0.0) { "Reset thresholds must be positive" }
    }

    private var estimate: RigidTransform3? = null
    private var lastTimeS = Double.NaN

    /** Current estimate, or null before the first sample. */
    public val current: RigidTransform3? get() = estimate

    /** True when the most recent update replaced the estimate rather than blending (first sample or reset). */
    public var lastUpdateWasReset: Boolean = false
        private set

    /** Adds a sample at [timeS] (monotonic seconds) and returns the new estimate. Out-of-order samples are rejected. */
    public fun update(sample: RigidTransform3, timeS: Double): RigidTransform3 {
        require(timeS.isFinite()) { "Time must be finite" }
        val prev = estimate
        if (prev == null || prev.rotation.angleTo(sample.rotation) > resetAngleRad ||
            (prev.translation - sample.translation).norm > resetDistance) {
            require(lastTimeS.isNaN() || timeS >= lastTimeS) { "Samples must be in time order" }
            estimate = sample; lastTimeS = timeS; lastUpdateWasReset = true
            return sample
        }
        require(timeS >= lastTimeS) { "Samples must be in time order" }
        val alpha = 1 - exp(-(timeS - lastTimeS) / timeConstantS)
        val r = prev.rotation.slerp(sample.rotation, alpha)
        val t = prev.translation + (sample.translation - prev.translation) * alpha
        estimate = RigidTransform3(r, t); lastTimeS = timeS; lastUpdateWasReset = false
        return estimate!!
    }

    public fun reset() { estimate = null; lastTimeS = Double.NaN; lastUpdateWasReset = false }
}
