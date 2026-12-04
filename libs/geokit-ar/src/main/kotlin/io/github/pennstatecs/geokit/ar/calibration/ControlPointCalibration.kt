package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.*

/**
 * The controls cannot determine the requested transform: too few controls, insufficient weighted spread, an
 * unobservable heading, coincident or collinear controls, or an ambiguous rotation. Distinct from other invalid input
 * (non-finite values, duplicate ids) and from arithmetic failures, which stay plain [IllegalArgumentException]s.
 */
public class InsufficientControlGeometryException(message: String) : IllegalArgumentException(message)

internal fun requireGeometry(condition: Boolean, message: () -> String) {
    if (!condition) throw InsufficientControlGeometryException(message())
}

/** Cartesian point in metres, in a caller-defined local east/north/up ordered frame. */
public data class CalibrationPoint(public val eastM: Double, public val northM: Double, public val upM: Double) {
    init { require(listOf(eastM,northM,upM).all { it.isFinite() }) }
}

/** Corresponding source and target points. Weight is positive and relative, not inferred from RTK status. */
public class ControlPoint(public val id: String, public val source: CalibrationPoint, public val target: CalibrationPoint, public val weight: Double = 1.0) {
    init { require(id.isNotBlank() && weight.isFinite() && weight > 0.0) }
}

/** Scale-preserving source-to-target transform. Positive heading rotates north toward east.
 * Both frames must already use ENU ordering, metres and compatible vertical references.
 */
public class HeadingTransform(public val headingDeg: Double, public val translation: CalibrationPoint) {
    init { require(headingDeg.isFinite()) }
    private val c = cos(Math.toRadians(headingDeg % 360.0))
    private val s = sin(Math.toRadians(headingDeg % 360.0))
    public fun apply(point: CalibrationPoint): CalibrationPoint = CalibrationPoint(
        c*point.eastM+s*point.northM+translation.eastM,
        -s*point.eastM+c*point.northM+translation.northM,
        point.upM+translation.upM)
    public fun inverse(point: CalibrationPoint): CalibrationPoint {
        val e=point.eastM-translation.eastM; val n=point.northM-translation.northM
        return CalibrationPoint(c*e-s*n,s*e+c*n,point.upM-translation.upM)
    }
}

/** Target minus transformed source, in metres. */
public class ControlResidual(public val id: String, public val delta: CalibrationPoint) {
    public val horizontalM: Double get() = hypot(delta.eastM,delta.northM)
    public val spatialM: Double get() = hypot(horizontalM,delta.upM)
}

/** Descriptive residual statistics, not independently verified accuracy.
 * RMS statistics are weighted; [maxSpatialM] is the largest individual residual regardless of weight,
 * so an acceptance limit on the worst point cannot be hidden by assigning it a small weight.
 */
public class ResidualReport internal constructor(
    residuals: List<ControlResidual>, public val horizontalRmsM: Double,
    public val verticalRmsM: Double, public val spatialRmsM: Double, public val maxSpatialM: Double,
) {
    public val residuals: List<ControlResidual> = java.util.Collections.unmodifiableList(ArrayList(residuals))
}

/** Fit and its in-sample residuals. Use evaluate with independent check points to assess generalization. */
public class CalibrationFit internal constructor(public val transform: HeadingTransform, public val fitResiduals: ResidualReport)

/**
 * A vertical-only fit: [fit] has zero heading and zero horizontal translation, and its residuals are full 3D.
 * [conditionalUpSigmaM] is the a-posteriori standard error of the vertical offset, √(Σwᵢrᵢ² / ((n − 1)·Σwᵢ)) over the
 * vertical residuals with relative weights; null with fewer than two controls. It is conditional on the relative
 * weights and exact source heights, describes vertical residual scatter only, and is not a field accuracy.
 */
public class VerticalFit internal constructor(public val fit: CalibrationFit, public val conditionalUpSigmaM: Double?)

/** Weighted rigid horizontal alignment with independent vertical translation. No scale, tilt or datum fitting. */
public object ControlPointCalibration {
    /** Translation-only solution, with heading fixed at zero. */
    public fun fitTranslation(points: List<ControlPoint>): CalibrationFit = fit(points,false)

    /** Weighted planar Procrustes alignment. Rejects coincident or effectively uninformative controls with
     * [InsufficientControlGeometryException]. [minBaselineM] is the minimum weighted RMS horizontal radius about the
     * weighted centroid, in each frame. It is a property of the weighted geometry: it does not depend on a common weight
     * scale or on the coordinates' absolute magnitude, and a control with a negligible relative weight adds little to it
     * (two controls weighted 1 : 1e-12 at 100 m have a weighted RMS radius of 0.1 mm). "Insufficient spread" (below
     * [minBaselineM]) is reported separately from "unobservable" (the weighted cross-covariance vanishes, e.g. a target
     * that mirrors a symmetric source).
     */
    public fun fitHeading(points: List<ControlPoint>, minBaselineM: Double = 0.01): CalibrationFit {
        require(minBaselineM.isFinite() && minBaselineM > 0.0)
        return fit(points,true,minBaselineM)
    }

    /** Weighted vertical offset only: east, north and heading are left unchanged. See [VerticalFit]. */
    public fun fitVertical(points: List<ControlPoint>): VerticalFit {
        fun vertical(p: CalibrationPoint) = CalibrationPoint(0.0, 0.0, p.upM)
        val translation = fit(points.map { ControlPoint(it.id, vertical(it.source), vertical(it.target), it.weight) }, false)
            .transform
        val fit = CalibrationFit(translation, evaluate(translation, points))
        val sigma = if (points.size < 2) null else {
            val w = weights(points)
            val norm = fit.fitResiduals.residuals.indices.fold(0.0) { h, i -> hypot(h, sqrt(w[i]) * fit.fitResiduals.residuals[i].delta.upM) }
            (norm / sqrt(w.sum()) / sqrt((points.size - 1).toDouble())).takeIf { it.isFinite() }
        }
        return VerticalFit(fit, sigma)
    }

    /** Evaluate a fixed transform on fit points or independent check points. No refitting or outlier removal.
     * Residuals or statistics that are not representable as finite doubles are rejected, never reported as a value.
     */
    public fun evaluate(transform: HeadingTransform, points: List<ControlPoint>): ResidualReport {
        val w = weights(points)
        val residuals = points.map { p ->
            val q = transform.apply(p.source)
            ControlResidual(p.id,CalibrationPoint(p.target.eastM-q.eastM,p.target.northM-q.northM,p.target.upM-q.upM))
        }
        return report(residuals,w)
    }

    private fun weights(points: List<ControlPoint>): DoubleArray {
        require(points.isNotEmpty() && points.map { it.id }.toSet().size == points.size)
        val max = points.maxOf { it.weight }
        return DoubleArray(points.size) { points[it].weight/max }.also { require(it.all { w -> w > 0.0 }) }
    }

    private fun fit(points: List<ControlPoint>, heading: Boolean, minBaselineM: Double = 0.01): CalibrationFit {
        val w=weights(points); val total=w.sum()
        fun centre(p: (ControlPoint)->CalibrationPoint): CalibrationPoint {
            val origin=p(points.first())
            fun mean(axis: (CalibrationPoint)->Double): Double =
                axis(origin)+points.indices.sumOf { i -> (w[i]/total)*(axis(p(points[i]))-axis(origin)) }
            return CalibrationPoint(mean { it.eastM },mean { it.northM },mean { it.upM })
        }
        val a=centre { it.source }; val b=centre { it.target }
        var degrees=0.0
        if (heading) {
            requireGeometry(points.size >= 2) { "Heading needs at least two controls" }
            val ae=DoubleArray(points.size) { points[it].source.eastM-a.eastM }
            val an=DoubleArray(points.size) { points[it].source.northM-a.northM }
            val be=DoubleArray(points.size) { points[it].target.eastM-b.eastM }
            val bn=DoubleArray(points.size) { points[it].target.northM-b.northM }
            val sa=ae.indices.maxOf { hypot(ae[it],an[it]) }
            val sb=be.indices.maxOf { hypot(be[it],bn[it]) }
            require(sa.isFinite() && sb.isFinite()) { "Control coordinates overflow" }
            requireGeometry(sa > 0.0 && sb > 0.0) { "Insufficient horizontal control spread: coincident controls" }
            val va=ae.indices.sumOf { w[it]*((ae[it]/sa).pow(2)+(an[it]/sa).pow(2)) }
            val vb=be.indices.sumOf { w[it]*((be[it]/sb).pow(2)+(bn[it]/sb).pow(2)) }
            requireGeometry(sa*sqrt(va/total) >= minBaselineM && sb*sqrt(vb/total) >= minBaselineM) { "Insufficient horizontal control spread" }
            val dot=ae.indices.sumOf { w[it]*((ae[it]/sa)*(be[it]/sb)+(an[it]/sa)*(bn[it]/sb)) }
            val cross=ae.indices.sumOf { w[it]*((an[it]/sa)*(be[it]/sb)-(ae[it]/sa)*(bn[it]/sb)) }
            requireGeometry(hypot(dot,cross)>1e-12*sqrt(va*vb)) { "Heading is unobservable" }
            degrees=Math.toDegrees(atan2(cross,dot))
        }
        val rotated=HeadingTransform(degrees,CalibrationPoint(0.0,0.0,0.0)).apply(a)
        val transform=HeadingTransform(degrees,CalibrationPoint(b.eastM-rotated.eastM,b.northM-rotated.northM,b.upM-rotated.upM))
        return CalibrationFit(transform,evaluate(transform,points))
    }
}

/** Weighted residual statistics shared by the heading and rigid fits; rejects non-finite results. */
internal fun report(residuals: List<ControlResidual>, w: DoubleArray): ResidualReport {
    require(residuals.all { it.spatialM.isFinite() }) { "Residual magnitude overflow" }
    fun rms(value: (ControlResidual)->Double): Double =
        residuals.indices.fold(0.0) { h,i -> hypot(h,sqrt(w[i])*value(residuals[i])) } / sqrt(w.sum())
    val r = ResidualReport(residuals,rms { it.horizontalM },rms { it.delta.upM },rms { it.spatialM },residuals.maxOf { it.spatialM })
    require(r.horizontalRmsM.isFinite() && r.verticalRmsM.isFinite() && r.spatialRmsM.isFinite()) { "Residual statistics overflow" }
    return r
}
