package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.*

/** Cartesian point in metres, in a caller-defined local east/north/up ordered frame. */
public class CalibrationPoint(public val eastM: Double, public val northM: Double, public val upM: Double) {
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

/** Descriptive weighted residual statistics, not independently verified accuracy. */
public class ResidualReport internal constructor(
    residuals: List<ControlResidual>, public val horizontalRmsM: Double,
    public val verticalRmsM: Double, public val spatialRmsM: Double, public val maxSpatialM: Double,
) {
    public val residuals: List<ControlResidual> = java.util.Collections.unmodifiableList(ArrayList(residuals))
}

/** Fit and its in-sample residuals. Use evaluate with independent check points to assess generalization. */
public class CalibrationFit internal constructor(public val transform: HeadingTransform, public val fitResiduals: ResidualReport)

/** Weighted rigid horizontal alignment with independent vertical translation. No scale, tilt or datum fitting. */
public object ControlPointCalibration {
    /** Translation-only solution, with heading fixed at zero. */
    public fun fitTranslation(points: List<ControlPoint>): CalibrationFit = fit(points,false)

    /** Weighted planar Procrustes alignment. Rejects coincident or effectively uninformative controls.
     * minBaselineM is the minimum weighted RMS horizontal spread in each frame.
     */
    public fun fitHeading(points: List<ControlPoint>, minBaselineM: Double = 0.01): CalibrationFit {
        require(minBaselineM.isFinite() && minBaselineM > 0.0)
        return fit(points,true,minBaselineM)
    }

    /** Evaluate a fixed transform on fit points or independent check points. No refitting or outlier removal. */
    public fun evaluate(transform: HeadingTransform, points: List<ControlPoint>): ResidualReport {
        val w = weights(points)
        val residuals = points.map { p ->
            val q = transform.apply(p.source)
            ControlResidual(p.id,CalibrationPoint(p.target.eastM-q.eastM,p.target.northM-q.northM,p.target.upM-q.upM))
        }
        fun rms(value: (ControlResidual)->Double): Double =
            residuals.indices.fold(0.0) { h,i -> hypot(h,sqrt(w[i])*value(residuals[i])) } / sqrt(w.sum())
        return ResidualReport(residuals,rms { it.horizontalM },rms { it.delta.upM },rms { it.spatialM },residuals.maxOf { it.spatialM })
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
            require(points.size >= 2)
            val ae=DoubleArray(points.size) { points[it].source.eastM-a.eastM }
            val an=DoubleArray(points.size) { points[it].source.northM-a.northM }
            val be=DoubleArray(points.size) { points[it].target.eastM-b.eastM }
            val bn=DoubleArray(points.size) { points[it].target.northM-b.northM }
            val sa=ae.indices.maxOf { hypot(ae[it],an[it]) }
            val sb=be.indices.maxOf { hypot(be[it],bn[it]) }
            require(sa.isFinite() && sb.isFinite() && sa > 0.0 && sb > 0.0)
            val va=ae.indices.sumOf { w[it]*((ae[it]/sa).pow(2)+(an[it]/sa).pow(2)) }
            val vb=be.indices.sumOf { w[it]*((be[it]/sb).pow(2)+(bn[it]/sb).pow(2)) }
            require(sa*sqrt(va/total) >= minBaselineM && sb*sqrt(vb/total) >= minBaselineM) { "Insufficient horizontal control spread" }
            val dot=ae.indices.sumOf { w[it]*((ae[it]/sa)*(be[it]/sb)+(an[it]/sa)*(bn[it]/sb)) }
            val cross=ae.indices.sumOf { w[it]*((an[it]/sa)*(be[it]/sb)-(ae[it]/sa)*(bn[it]/sb)) }
            require(hypot(dot,cross)>1e-12*sqrt(va*vb)) { "Heading is unobservable" }
            degrees=Math.toDegrees(atan2(cross,dot))
        }
        val rotated=HeadingTransform(degrees,CalibrationPoint(0.0,0.0,0.0)).apply(a)
        val transform=HeadingTransform(degrees,CalibrationPoint(b.eastM-rotated.eastM,b.northM-rotated.northM,b.upM-rotated.upM))
        return CalibrationFit(transform,evaluate(transform,points))
    }
}
