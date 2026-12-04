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
        val w = weights ?: DoubleArray(rotations.size) { 1.0 }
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
            mt = m; rmsT = sqrt(d.indices.sumOf { w[it] * d[it] * d[it] } / sw); maxT = d.maxOrNull()
        }
        return PoseSpread(mean, rmsA, angles.maxOrNull()!!, mt, rmsT, maxT, gap, rotations.size)
    }

    private fun markley(rotations: List<Rotation3>, weights: DoubleArray?): Pair<Rotation3, Double> {
        require(rotations.isNotEmpty()) { "No rotations" }
        val w = weights ?: DoubleArray(rotations.size) { 1.0 }
        require(w.size == rotations.size && w.all { it.isFinite() && it > 0.0 }) { "Weights must be positive and finite" }
        val m = DoubleArray(16)
        rotations.forEachIndexed { i, r ->
            val q = doubleArrayOf(r.w, r.x, r.y, r.z)
            for (a in 0..3) for (b in 0..3) m[a * 4 + b] += w[i] * q[a] * q[b]
        }
        val (vals, vecs) = jacobiEigen(m, 4)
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

/** Ascending eigenvalues and matching eigenvectors (as rows) of a symmetric n×n matrix, row-major, by cyclic Jacobi. */
internal fun jacobiEigen(m: DoubleArray, n: Int): Pair<DoubleArray, Array<DoubleArray>> {
    val a = Array(n) { i -> DoubleArray(n) { j -> m[i * n + j] } }
    val v = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    for (sweep in 0 until 100) {
        var off = 0.0; var diag = 0.0
        for (i in 0 until n) { diag += a[i][i] * a[i][i]; for (j in i + 1 until n) off += a[i][j] * a[i][j] }
        if (off <= 1e-34 * diag || off == 0.0) break
        for (p in 0 until n) for (q in p + 1 until n) {
            if (a[p][q] == 0.0) continue
            val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
            val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
            val c = 1 / sqrt(t * t + 1); val s = t * c
            for (k in 0 until n) { val x = a[k][p]; val y = a[k][q]; a[k][p] = c * x - s * y; a[k][q] = s * x + c * y }
            for (k in 0 until n) { val x = a[p][k]; val y = a[q][k]; a[p][k] = c * x - s * y; a[q][k] = s * x + c * y }
            for (k in 0 until n) { val x = v[k][p]; val y = v[k][q]; v[k][p] = c * x - s * y; v[k][q] = s * x + c * y }
        }
    }
    val order = (0 until n).sortedBy { a[it][it] }
    return DoubleArray(n) { a[order[it]][order[it]] } to Array(n) { i -> DoubleArray(n) { k -> v[k][order[i]] } }
}
