package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.CovarianceValidation
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.TransformUncertainty
import io.github.pennstatecs.geokit.geometry.Vector3
import kotlin.math.sqrt

/**
 * A rigid transform with its parameter covariance in the geokit-core [TransformUncertainty] convention, expressed about
 * [sourceOrigin]: target = [transform].apply(source − [sourceOrigin]). Covariance order (δθE, δθN, δθU, δtE, δtN, δtU),
 * row-major, rad² / rad·m / m².
 */
public class CoreRigidUncertainty internal constructor(
    public val sourceOrigin: Vector3,
    public val transform: RigidTransform3,
    covariance: DoubleArray,
) {
    private val c = covariance.copyOf()
    public fun covariance(): DoubleArray = c.copyOf()

    /** Target position of an absolute source point. */
    public fun apply(source: Vector3): Vector3 = transform.applyPoint(source - sourceOrigin)

    /** Target-frame covariance of an absolute source point (transform uncertainty only). */
    public fun propagate(source: Vector3, sourceCovariance: CartesianCovariance? = null): CartesianCovariance =
        TransformUncertainty.propagate(transform, c, source - sourceOrigin, sourceCovariance)

    /**
     * Placement uncertainty of a model footprint (for example its corners or outline vertices, absolute source
     * coordinates): per-vertex covariance and the worst horizontal ellipse at [probability].
     */
    public fun footprint(vertices: List<Vector3>, probability: Double = 0.95): FootprintUncertainty {
        require(vertices.isNotEmpty()) { "No footprint vertices" }
        val covs = vertices.map { propagate(it) }
        val ellipses = covs.map { it.horizontal().confidenceEllipse(probability) }
        val worst = ellipses.indices.maxBy { ellipses[it].semiMajorM }
        val vert = covs.map { sqrt(maxOf(0.0, it.zz)) }
        return FootprintUncertainty(vertices.toList(), covs, ellipses.map { it.semiMajorM }, worst, vert.max(), probability)
    }
}

/** Per-vertex placement uncertainty of a footprint (see [CoreRigidUncertainty.footprint]). */
public class FootprintUncertainty internal constructor(
    public val vertices: List<Vector3>,
    public val covariances: List<CartesianCovariance>,
    /** Horizontal confidence-ellipse semi-major axis per vertex, metres, at [probability]. */
    public val horizontalSemiMajorM: List<Double>,
    /** Index of the vertex with the largest horizontal semi-major axis. */
    public val worstVertex: Int,
    /** Largest vertical standard deviation over the vertices, metres. */
    public val maxVerticalSigmaM: Double,
    public val probability: Double,
) {
    public val maxHorizontalSemiMajorM: Double get() = horizontalSemiMajorM[worstVertex]
}

/**
 * Converts between geokit-ar's calibration types and geokit-core's transform-uncertainty convention.
 *
 * Both libraries perturb rotation the same way (left-multiplicative, R = exp([δθ]×)·R̂, δθ in the TARGET frame), so the
 * conversion is NOT a free reordering in general: it depends on the point the translation refers to.
 *
 * [RigidCalibrationUncertainty] (centred form): b = R̂(a − c) + s, parameters (s, δθ) about the weighted centroid c.
 * Core about a source origin o: b = R̂(a − o) + t_o, so t_o = s + R̂(o − c). Perturbing,
 *
 *     δθ′  = δθ
 *     δt_o = ds + δθ × R̂(o − c) = ds − [R̂(o − c)]× δθ
 *
 * Jacobian J (core order ← (s, δθ)) = [[0, I], [I, −[R̂(o − c)]×]], and C_core = J·C·Jᵀ. With o = c it is a pure block
 * permutation; with o = 0 it reproduces [RigidCalibrationUncertainty.parameterCovariance] (reordered), whose rotation
 * lever arm grows with |c|. Prefer o = c (the default): the covariance is then best conditioned and propagation at a
 * point a uses the short lever arm a − c.
 */
public object CalibrationUncertaintyBridge {
    public fun toCore(t: RigidTransform3D): RigidTransform3 =
        RigidTransform3(Rotation3.fromMatrixRowMajor(t.rotation()), t.translation.let { Vector3(it.eastM, it.northM, it.upM) })

    public fun fromCore(t: RigidTransform3): RigidTransform3D =
        RigidTransform3D(t.rotation.matrixRowMajor(), CalibrationPoint(t.translation.x, t.translation.y, t.translation.z))

    /** J (6×6, row-major) mapping centred (sE, sN, sU, δθE, δθN, δθU) to core (δθ, δt_o) about [sourceOrigin]. */
    public fun jacobian(u: RigidCalibrationUncertainty, sourceOrigin: Vector3): DoubleArray {
        val r = u.transform.rotation()
        val d = Vector3(sourceOrigin.x - u.centroid.eastM, sourceOrigin.y - u.centroid.northM, sourceOrigin.z - u.centroid.upM)
        val l = Vector3(r[0] * d.x + r[1] * d.y + r[2] * d.z, r[3] * d.x + r[4] * d.y + r[5] * d.z, r[6] * d.x + r[7] * d.y + r[8] * d.z)
        val sk = doubleArrayOf(0.0, -l.z, l.y, l.z, 0.0, -l.x, -l.y, l.x, 0.0)
        val j = DoubleArray(36)
        for (k in 0..2) { j[6 * k + 3 + k] = 1.0; j[6 * (3 + k) + k] = 1.0 }
        for (a in 0..2) for (b in 0..2) j[6 * (3 + a) + 3 + b] = -sk[3 * a + b]
        return j
    }

    /** [u] in core convention about [sourceOrigin] (default: the centroid). */
    public fun toCore(u: RigidCalibrationUncertainty, sourceOrigin: Vector3 = u.centroid.let { Vector3(it.eastM, it.northM, it.upM) }): CoreRigidUncertainty {
        // Clamp rounding-level negative eigenvalues first: J scales them by the lever arm |o − c|², so at a far origin a
        // −10⁻¹³-relative input eigenvalue became −6·10⁻⁶ against an output tolerance of 9·10⁻⁸ and was rejected.
        val j = jacobian(u, sourceOrigin); val c = CovarianceValidation.clampRoundingNegative(u.centredParameterCovariance(), 6)
        val out = DoubleArray(36) { k -> val i = k / 6; val m = k % 6
            (0..5).sumOf { a -> (0..5).sumOf { b -> j[6 * i + a] * c[6 * a + b] * j[6 * m + b] } } }
        for (i in 0..5) for (m in i + 1..5) { val s = 0.5 * (out[6 * i + m] + out[6 * m + i]); out[6 * i + m] = s; out[6 * m + i] = s }
        CovarianceValidation.requireValid(out, 6)
        return CoreRigidUncertainty(sourceOrigin, toCore(u.transform).rebased(sourceOrigin, Vector3.ZERO), out)
    }
}
