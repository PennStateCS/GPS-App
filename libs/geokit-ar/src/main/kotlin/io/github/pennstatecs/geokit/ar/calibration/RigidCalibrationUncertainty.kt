package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.confidenceEllipsoid
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Rotational observability of a control network: the weighted rotational information (inertia) tensor
 * T = Σ wᵢ (|qᵢ|² I − qᵢ qᵢᵀ) / Σ wᵢ of the centred control coordinates qᵢ, in square metres (mean squared lever arm).
 * A small rotation δθ about a unit axis u moves the controls by an RMS of |δθ| · √(uᵀ T u), so the eigenvalues measure how
 * well rotation about each principal axis is observed (zero: unobservable, e.g. rotation about the line of collinear
 * controls).
 *
 * Axes are unit vectors in the frame stated by the producer ([RigidCalibrationUncertainty.observability]: target frame,
 * the frame of the rotation perturbation; [RigidCalibrationDiagnostics.rotationObservability]: source frame). An axis is
 * null when its eigenvalue is repeated (within 1e-9 of the largest), because the direction is then not unique.
 * Descriptive only: no surveying pass/fail threshold is implied; callers set their own acceptance policy.
 */
public class RotationObservability internal constructor(eigenvalues: DoubleArray, axes: DoubleArray, private val repeated: BooleanArray) {
    private val e = eigenvalues.copyOf()
    private val a = axes.copyOf()

    /** Principal rotational information, descending, m² (mean squared lever arm about each principal axis). */
    public fun informationEigenvaluesM2(): DoubleArray = e.copyOf()

    /** Axis of the largest information (best observed rotation), or null when not unique. */
    public fun strongestAxis(): DoubleArray? = axis(0)

    /** Axis of the smallest information (weakest observed rotation), or null when not unique. */
    public fun weakestAxis(): DoubleArray? = axis(2)

    /** RMS lever arm of the weakest rotation, √λmin, metres. */
    public val weakestLeverArmM: Double get() = sqrt(e[2])

    /** λmin / λmax in [0, 1]; null when all controls coincide (λmax = 0). Smaller is worse conditioned. */
    public val relativeConditioning: Double? get() = if (e[0] > 0.0) e[2] / e[0] else null

    /** True when rotation about some axis is numerically unobservable: λmin ≤ 1e-12 λmax (the symmetric eigensolver
     * resolves eigenvalues to ~1e-15 of λmax, so smaller values are indistinguishable from zero), or no spread at all.
     * Not a surveying threshold: inspect [relativeConditioning] for poorly conditioned but observable networks. */
    public val rankDeficient: Boolean get() = !(e[0] > 0.0) || e[2] <= 1e-12 * e[0]

    private fun axis(i: Int): DoubleArray? = if (repeated[i] || !(e[0] > 0.0)) null else DoubleArray(3) { a[3 * i + it] }

    internal companion object {
        /** Eigen-decomposition with geokit-core's validated symmetric solver (via the confidence ellipsoid). */
        fun of(q: List<DoubleArray>, w: DoubleArray): RotationObservability {
            val total = w.sum()
            fun t(i: Int, j: Int) = q.indices.sumOf { k ->
                val v = q[k]; val sq = v[0] * v[0] + v[1] * v[1] + v[2] * v[2]
                w[k] / total * ((if (i == j) sq else 0.0) - v[i] * v[j])
            }
            val tensor = CartesianCovariance(t(0, 0), t(1, 1), t(2, 2), t(0, 1), t(0, 2), t(1, 2))
            val ell = tensor.confidenceEllipsoid(P)
            val k = UNIT_AXIS * UNIT_AXIS
            val ev = DoubleArray(3) { val s = ell.semiAxesM()[it]; s * s / k }
            val rep = BooleanArray(3) { i -> (0..2).any { j -> j != i && kotlin.math.abs(ev[i] - ev[j]) <= 1e-9 * ev[0] } }
            return RotationObservability(ev, ell.directions(), rep)
        }
        private const val P = 0.5
        private val UNIT_AXIS = CartesianCovariance(1.0, 1.0, 1.0, 0.0, 0.0, 0.0).confidenceEllipsoid(P).semiAxesM()[0]
    }
}

/**
 * First-order uncertainty of a full 3-D rigid calibration ([RigidCalibration.fit]).
 *
 * **Model.** bᵢ = R aᵢ + t + εᵢ with exact source controls aᵢ, independent isotropic target errors Cov(εᵢ) = σ²/wᵢ · I₃.
 * **Rotation perturbation (left-multiplicative, target frame):** R = exp([δθ]×) R̂, δθ a rotation vector in radians about
 * target-frame (east, north, up) axes — the same convention as the Gauss–Newton polish in [RigidCalibration.fit].
 * **Centred parameters:** bᵢ = R (aᵢ − c) + s with c = [centroid] (weighted source centroid) and s the target-frame
 * position of c. Jacobian per control: [I₃ | −[R̂(aᵢ − c)]×].
 *
 * Parameter order everywhere: (sE, sN, sU, δθE, δθN, δθU) for the centred form, (tE, tN, tU, δθE, δθN, δθU) for the
 * origin form, row-major 6×6. Units: translation block m², rotation block rad², cross block m·rad.
 * Origin translation t = s − R c, so dt = ds + [R̂ c]× δθ; cross-covariances are kept. For large coordinates (SPCS, UTM,
 * ECEF) the origin form is dominated by the lever arm |c|; prediction always uses the centred form.
 *
 * Absolute weights: C = (Aᵀ W A)⁻¹. Relative weights: C = σ̂₀² (Aᵀ W A)⁻¹ with σ̂₀² = Σ wᵢ |rᵢ|² / (3n − 6).
 * Linearised at the fit; optimistic for weak geometry, large noise or far extrapolation. Says nothing about systematic
 * error, AR drift or absolute surveying accuracy.
 */
public class RigidCalibrationUncertainty internal constructor(
    public val transform: RigidTransform3D,
    /** Weighted source centroid c: reference point of the centred parameters. */
    public val centroid: CalibrationPoint,
    centredCovariance: DoubleArray,
    /** Redundancy 3n − 6. */
    public val degreesOfFreedom: Int,
    /** Rotational observability, axes in the target frame. */
    public val observability: RotationObservability,
) {
    private val cc = centredCovariance.copyOf()
    private val r = transform.rotation()

    /** 6×6 covariance of (s, δθ) — translation of the centroid and rotation vector. */
    public fun centredParameterCovariance(): DoubleArray = cc.copyOf()

    /** 6×6 covariance of (t, δθ) — translation at the source origin and rotation vector: M C Mᵀ, M = [[I, [R̂c]×], [0, I]]. */
    public fun parameterCovariance(): DoubleArray {
        val rc = rotate(doubleArrayOf(centroid.eastM, centroid.northM, centroid.upM))
        val m = Array(6) { i -> DoubleArray(6) { j -> if (i == j) 1.0 else 0.0 } }
        val sk = skew(rc)
        for (i in 0..2) for (j in 0..2) m[i][3 + j] = sk[3 * i + j]
        return DoubleArray(36) { k -> val i = k / 6; val j = k % 6
            (0..5).sumOf { a -> (0..5).sumOf { b -> m[i][a] * cc[6 * a + b] * m[j][b] } } }
    }

    /** Covariance of the centroid's target position s (m²). */
    public fun centroidTranslationCovariance(): CartesianCovariance = block(0)

    /** 3×3 covariance of the rotation vector δθ (rad², target-frame axes), row-major. */
    public fun rotationCovarianceRad2(): DoubleArray = DoubleArray(9) { cc[6 * (3 + it / 3) + 3 + it % 3] }

    /** 1σ of the rotation vector components (rad). */
    public fun rotationSigmaRad(): DoubleArray = DoubleArray(3) { sqrt(max(0.0, cc[7 * (3 + it)])) }

    /** 3×3 cross-covariance Cov(s, δθ) (m·rad), row-major (rows s, columns δθ). */
    public fun translationRotationCovariance(): DoubleArray = DoubleArray(9) { cc[6 * (it / 3) + 3 + it % 3] }

    /** Parameter-only covariance of the calibrated position of [point] (target ENU, m²): J C Jᵀ, J = [I | −[R̂(p − c)]×]. */
    public fun propagated(point: CalibrationPoint): CartesianCovariance {
        val q = rotate(doubleArrayOf(point.eastM - centroid.eastM, point.northM - centroid.northM, point.upM - centroid.upM))
        val sk = skew(q)
        val j = Array(3) { i -> DoubleArray(6) { k -> if (k < 3) (if (i == k) 1.0 else 0.0) else -sk[3 * i + k - 3] } }
        fun e(a: Int, b: Int) = (0..5).sumOf { k -> (0..5).sumOf { l -> j[a][k] * cc[6 * k + l] * j[b][l] } }
        val x = max(0.0, e(0, 0)); val y = max(0.0, e(1, 1)); val z = max(0.0, e(2, 2))
        fun cross(a: Int, b: Int, d: Double, f: Double): Double { val bound = sqrt(d) * sqrt(f); return (0.5 * e(a, b) + 0.5 * e(b, a)).coerceIn(-bound, bound) }
        return CartesianCovariance(x, y, z, cross(0, 1, x, y), cross(0, 2, x, z), cross(1, 2, y, z))
    }

    /** [propagated] plus an independent source-point covariance rotated into the target frame (R̂ S R̂ᵀ). Never use for a
     * point whose errors are correlated with the fit, such as one of its own controls. */
    public fun propagatedWithIndependentPoint(point: CalibrationPoint, source: CartesianCovariance): CartesianCovariance {
        val a = propagated(point); val b = source.transform(r)
        return CartesianCovariance(a.xx + b.xx, a.yy + b.yy, a.zz + b.zz, a.xy + b.xy, a.xz + b.xz, a.yz + b.yz)
    }

    private fun block(o: Int): CartesianCovariance = CartesianCovariance(cc[7 * o], cc[7 * (o + 1)], cc[7 * (o + 2)],
        cc[6 * o + o + 1], cc[6 * o + o + 2], cc[6 * (o + 1) + o + 2])

    private fun rotate(v: DoubleArray) = DoubleArray(3) { i -> (0..2).sumOf { r[3 * i + it] * v[it] } }
}

internal fun skew(v: DoubleArray): DoubleArray = doubleArrayOf(0.0, -v[2], v[1], v[2], 0.0, -v[0], -v[1], v[0], 0.0)

/** Uncertainty and observability for full 3-D rigid calibrations. */
public object RigidCalibrationDiagnostics {
    /**
     * Fits ([RigidCalibration.fit]) and returns its first-order uncertainty. Absolute weights are inverse variances per
     * target coordinate; relative weights scale by σ̂₀² (always estimable: n ≥ 3 gives 3n − 6 ≥ 3 degrees of freedom, but
     * exact controls leave σ̂₀² at roundoff). A design whose rotation is not observable after the fit's own checks
     * throws [InsufficientControlGeometryException]; an unrepresentable covariance throws IllegalStateException.
     */
    @JvmStatic
    public fun uncertainty(points: List<ControlPoint>, absoluteWeights: Boolean): RigidCalibrationUncertainty {
        val fit = RigidCalibration.fit(points)
        val r = fit.transform.rotation()
        val maxW = points.maxOf { it.weight }; val w = DoubleArray(points.size) { points[it].weight / maxW }
        val total = w.sum(); val o = points.first().source
        fun mean(axis: (CalibrationPoint) -> Double) = axis(o) + points.indices.sumOf { w[it] / total * (axis(points[it].source) - axis(o)) }
        val c = CalibrationPoint(mean { it.eastM }, mean { it.northM }, mean { it.upM })
        val q = points.map { p ->
            val v = doubleArrayOf(p.source.eastM - c.eastM, p.source.northM - c.northM, p.source.upM - c.upM)
            DoubleArray(3) { i -> (0..2).sumOf { r[3 * i + it] * v[it] } }
        }
        val rows = ArrayList<DoubleArray>(); val obs = ArrayList<Double>(); val wts = ArrayList<Double>()
        points.forEachIndexed { i, p ->
            val pred = fit.transform.apply(p.source); val sk = skew(q[i])
            val res = doubleArrayOf(p.target.eastM - pred.eastM, p.target.northM - pred.northM, p.target.upM - pred.upM)
            for (k in 0..2) {
                rows += DoubleArray(6) { j -> if (j < 3) (if (j == k) 1.0 else 0.0) else -sk[3 * k + j - 3] }
                obs += res[k]; wts += p.weight
            }
        }
        val ls = try { WeightedLeastSquares.solve(rows.toTypedArray(), obs.toDoubleArray(), wts.toDoubleArray()) }
            catch (e: IllegalArgumentException) { throw InsufficientControlGeometryException("Rotation is not observable: ${e.message}") }
        val cov = if (absoluteWeights) ls.knownVarianceCovariance() else checkNotNull(ls.estimatedParameterCovariance())
        return RigidCalibrationUncertainty(fit.transform, c, cov, ls.degreesOfFreedom, RotationObservability.of(q, w))
    }

    /** Rotational observability of the source geometry alone (axes in the source frame), without fitting: defined for
     * any controls, including collinear or coincident ones (then [RotationObservability.rankDeficient]). */
    @JvmStatic
    public fun rotationObservability(points: List<ControlPoint>): RotationObservability {
        require(points.isNotEmpty() && points.map { it.id }.toSet().size == points.size)
        val maxW = points.maxOf { it.weight }; val w = DoubleArray(points.size) { points[it].weight / maxW }
        require(w.all { it > 0.0 }) { "Unrepresentable weight ratio" }
        val total = w.sum(); val o = points.first().source
        val m = DoubleArray(3) { k -> points.indices.sumOf { w[it] / total * (coord(points[it].source, k) - coord(o, k)) } }
        return RotationObservability.of(points.map { p -> DoubleArray(3) { k -> coord(p.source, k) - coord(o, k) - m[k] } }, w)
    }

    private fun coord(p: CalibrationPoint, k: Int) = when (k) { 0 -> p.eastM; 1 -> p.northM; else -> p.upM }
}
