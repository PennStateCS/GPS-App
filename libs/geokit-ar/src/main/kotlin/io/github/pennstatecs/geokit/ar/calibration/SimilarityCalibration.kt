package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.abs

/** Source-to-target similarity in compatible right-handed Cartesian metre frames.
 * For column vectors, target = scale * R * source + translation. R is proper and row-major.
 * Evaluation uses the control centroids as pivots to retain precision near the surveyed site.
 */
public class SimilarityTransform3D internal constructor(
    public val scale: Double,
    rotation: DoubleArray,
    private val sourceCenter: CalibrationPoint,
    private val targetCenter: CalibrationPoint,
) {
    private val orientation = RigidTransform3D(rotation, CalibrationPoint(0.0, 0.0, 0.0))
    init { require(scale.isFinite() && scale > 0.0) }

    public val translation: CalibrationPoint = apply(CalibrationPoint(0.0, 0.0, 0.0))
    public fun rotation(): DoubleArray = orientation.rotation()

    public fun apply(point: CalibrationPoint): CalibrationPoint {
        val q = orientation.apply(difference(point, sourceCenter))
        return CalibrationPoint(targetCenter.eastM + scale * q.eastM, targetCenter.northM + scale * q.northM,
            targetCenter.upM + scale * q.upM)
    }

    public fun inverse(point: CalibrationPoint): CalibrationPoint {
        val q = difference(point, targetCenter)
        val p = orientation.inverse(CalibrationPoint(q.eastM / scale, q.northM / scale, q.upM / scale))
        return CalibrationPoint(sourceCenter.eastM + p.eastM, sourceCenter.northM + p.northM, sourceCenter.upM + p.upM)
    }
}

private fun difference(a: CalibrationPoint, b: CalibrationPoint) =
    CalibrationPoint(a.eastM - b.eastM, a.northM - b.northM, a.upM - b.upM)

public class SimilarityCalibrationFit internal constructor(
    public val transform: SimilarityTransform3D,
    public val fitResiduals: ResidualReport,
    /** False for planar or numerically unresolved handedness. An independent off-plane check is informative. */
    public val handednessResolved: Boolean,
    /** Advisory comparison with the caller's project-specific range. The estimate is never clamped. */
    public val scaleOutsideRange: Boolean,
    /** Rotational conditioning of the weighted source controls, in source metres. */
    public val observability: RotationObservability,
)

/** Explicit weighted similarity fit. Call RigidCalibration.fit when scale must remain fixed.
 * Independent checks must be evaluated separately with [evaluate]. No surveying acceptance policy is implicit.
 */
public object SimilarityCalibration {
    public fun fit(points: List<ControlPoint>, minScale: Double, maxScale: Double): SimilarityCalibrationFit {
        require(minScale.isFinite() && maxScale.isFinite() && minScale > 0.0 && maxScale >= minScale)
        requireGeometry(points.size >= 3) { "Similarity fit needs at least three controls" }
        val w = registrationWeights(points)
        val a = CenteredControls(points, w) { it.source }
        val b = CenteredControls(points, w) { it.target }
        val cross = crossCovariance(a.unit, b.unit, w)

        // A negative full-rank cross moment prefers a reflection. With planar controls its sign
        // is unobservable. Scale the determinant test by the cube of the largest matrix element.
        val peak = cross.maxOf { abs(it) }
        requireGeometry(peak > 0.0) { "Unobservable similarity rotation" }
        val m = DoubleArray(9) { cross[it] / peak }
        val det = m[0] * (m[4]*m[8] - m[5]*m[7]) - m[1] * (m[3]*m[8] - m[5]*m[6]) +
            m[2] * (m[3]*m[7] - m[4]*m[6])
        val signTolerance = 64 * Math.ulp(1.0)
        requireGeometry(det >= -signTolerance) { "Controls favor a reflection; verify axis handedness and pair identities" }

        // Positive scale and proper rotation have the same maximizing cross term as Horn's rigid fit.
        val r = RigidCalibration.rotation(cross, a.unit, b.unit, w)
        val total = w.sum()
        val variance = a.unit.indices.sumOf { i -> w[i] / total * a.unit[i].sumOf { it * it } }
        val dot = cross.indices.sumOf { k -> cross[k] * r[3 * (k % 3) + k / 3] }
        val scale = (dot / variance) * (b.radius / a.radius)
        require(scale.isFinite() && scale > 0.0) { "Uniform scale is unrepresentable" }
        fun point(v: DoubleArray) = CalibrationPoint(v[0], v[1], v[2])
        val transform = SimilarityTransform3D(scale, r, point(a.center), point(b.center))
        return SimilarityCalibrationFit(transform, evaluate(transform, points), det > signTolerance,
            scale !in minScale..maxScale, RigidCalibrationDiagnostics.rotationObservability(points))
    }

    /** Residuals are target minus prediction. RMS is weighted, and maximum includes every observation. */
    public fun evaluate(transform: SimilarityTransform3D, points: List<ControlPoint>): ResidualReport {
        val weights = registrationWeights(points)
        return report(points.map { ControlResidual(it.id, difference(it.target, transform.apply(it.source))) }, weights)
    }
}
