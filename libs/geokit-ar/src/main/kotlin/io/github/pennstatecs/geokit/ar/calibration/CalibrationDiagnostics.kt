package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import kotlin.math.*

/** Linearized uncertainty of a heading/translation fit. Parameter order E,N,U,heading radians
 * (translation only: E,N,U). Conditional on exact source controls, independent isotropic target
 * errors, and the specified weights. Does not account for systematic error or AR drift.
 */
public class CalibrationUncertainty internal constructor(
    public val transform: HeadingTransform, public val includesHeading: Boolean,
    covariance: DoubleArray,
) {
    private val c=covariance.copyOf()
    public fun parameterCovariance():DoubleArray=c.copyOf()
    /** Parameter-only uncertainty at an arbitrary source point, in target ENU square metres. */
    public fun propagated(point:CalibrationPoint):CartesianCovariance {
        val n=if(includesHeading)4 else 3
        val j=calibrationJacobian(transform,point,includesHeading)
        fun element(a:Int,b:Int):Double=(0 until n).sumOf { k -> (0 until n).sumOf { l -> j[a][k]*c[k*n+l]*j[b][l] } }
        val x=max(0.0,element(0,0));val y=max(0.0,element(1,1));val z=max(0.0,element(2,2))
        fun cross(a:Int,b:Int,d:Double,e:Double):Double {
            val bound=sqrt(d)*sqrt(e)
            return (element(a,b)*.5+element(b,a)*.5).coerceIn(-bound,bound)
        }
        return CartesianCovariance(x,y,z,cross(0,1,x,y),cross(0,2,x,z),cross(1,2,y,z))
    }
    /** Also propagates an independent source-point covariance. Never use for a correlated fit control. */
    public fun propagatedWithIndependentPoint(point:CalibrationPoint,source:CartesianCovariance):CartesianCovariance {
        val a=propagated(point);val h=Math.toRadians(transform.headingDeg%360)
        val b=source.transform(doubleArrayOf(cos(h),sin(h),0.0,-sin(h),cos(h),0.0,0.0,0.0,1.0))
        return CartesianCovariance(a.xx+b.xx,a.yy+b.yy,a.zz+b.zz,a.xy+b.xy,a.xz+b.xz,a.yz+b.yz)
    }
}

internal fun calibrationJacobian(t:HeadingTransform,p:CalibrationPoint,heading:Boolean):Array<DoubleArray> {
    if(!heading)return arrayOf(doubleArrayOf(1.0,0.0,0.0),doubleArrayOf(0.0,1.0,0.0),doubleArrayOf(0.0,0.0,1.0))
    val h=Math.toRadians(t.headingDeg%360);val c=cos(h);val s=sin(h)
    return arrayOf(doubleArrayOf(1.0,0.0,0.0,-s*p.eastM+c*p.northM),
        doubleArrayOf(0.0,1.0,0.0,-c*p.eastM-s*p.northM),doubleArrayOf(0.0,0.0,1.0,0.0))
}

/** Held-out residual, or a reason the remaining controls cannot support the fit. */
public class HeldOutControl internal constructor(public val id:String,public val residual:ControlResidual?,public val unavailableReason:String?)

/** Weighted horizontal geometry in the source frame: RMS radius and principal RMS spreads.
 * Minor/major ratio describes distribution, not heading observability (two separated controls
 * suffice for heading). Not a pass/fail criterion; thresholds are caller policy.
 */
public class ControlGeometry internal constructor(public val count:Int,public val rmsRadiusM:Double,public val majorSpreadM:Double,public val minorSpreadM:Double) {
    public val spreadRatio:Double? get()=if(majorSpreadM>0)minorSpreadM/majorSpreadM else null
}

/** Robust fit output. Weights are relative multipliers of original weights, in input order.
 * The residual report includes all original controls, including downweighted controls.
 */
public class RobustCalibration internal constructor(public val fit:CalibrationFit,weights:DoubleArray,public val converged:Boolean,public val iterations:Int) {
    private val w=weights.copyOf()
    public fun weightMultipliers():DoubleArray=w.copyOf()
}

/** Additional diagnostics, opt-in; no change to existing calibration behavior. */
public object CalibrationDiagnostics {
    /** Absolute weights = inverse variance per target coordinate, or estimate common variance
     * from residuals for relative weights. Null when relative variance has no redundancy.
     */
    public fun uncertainty(points:List<ControlPoint>,heading:Boolean,absoluteWeights:Boolean):CalibrationUncertainty? {
        val f=if(heading)ControlPointCalibration.fitHeading(points) else ControlPointCalibration.fitTranslation(points)
        val rows=ArrayList<DoubleArray>();val obs=ArrayList<Double>();val w=ArrayList<Double>()
        for(p in points) {
            val q=f.transform.apply(p.source)
            rows.addAll(calibrationJacobian(f.transform,p.source,heading))
            obs.add(p.target.eastM-q.eastM);obs.add(p.target.northM-q.northM);obs.add(p.target.upM-q.upM)
            repeat(3){w.add(p.weight)}
        }
        val ls=WeightedLeastSquares.solve(rows.toTypedArray(),obs.toDoubleArray(),w.toDoubleArray())
        val covariance=if(absoluteWeights)ls.knownVarianceCovariance() else ls.estimatedParameterCovariance()?:return null
        return CalibrationUncertainty(f.transform,heading,covariance)
    }
    /** Each point is predicted by a fit that excludes it. Failures are returned per point. */
    public fun leaveOneOut(points:List<ControlPoint>,heading:Boolean):List<HeldOutControl> {
        require(points.isNotEmpty()&&points.map{it.id}.toSet().size==points.size)
        return points.indices.map { i ->
            val p=points[i];val rest=points.filterIndexed{j,_->j!=i}
            try {
                val f=if(heading)ControlPointCalibration.fitHeading(rest) else ControlPointCalibration.fitTranslation(rest)
                HeldOutControl(p.id,ControlPointCalibration.evaluate(f.transform,listOf(p)).residuals.single(),null)
            } catch(e:IllegalArgumentException){HeldOutControl(p.id,null,e.message?:"Insufficient control geometry")}
        }
    }
    /** Weighted population geometry (not sample covariance of GNSS observations). */
    public fun geometry(points:List<ControlPoint>):ControlGeometry {
        require(points.isNotEmpty()&&points.map{it.id}.toSet().size==points.size)
        val max=points.maxOf{it.weight};val w=points.map{it.weight/max};val sum=w.sum()
        val o=points.first().source
        val e=points.indices.sumOf{w[it]/sum*(points[it].source.eastM-o.eastM)}
        val n=points.indices.sumOf{w[it]/sum*(points[it].source.northM-o.northM)}
        val de=points.map{it.source.eastM-o.eastM-e};val dn=points.map{it.source.northM-o.northM-n}
        val a=points.indices.sumOf{w[it]/sum*de[it]*de[it]}
        val b=points.indices.sumOf{w[it]/sum*dn[it]*dn[it]}
        val c=points.indices.sumOf{w[it]/sum*de[it]*dn[it]}
        require(listOf(a,b,c).all(Double::isFinite))
        val gap=hypot(a-b,2*c)
        return ControlGeometry(points.size,sqrt(a+b),sqrt(max(0.0,(a+b+gap)/2)),sqrt(max(0.0,(a+b-gap)/2)))
    }
    /** Huber IRLS with caller-specified residual cutoff in metres. No point is deleted.
     * Points with multiplier below one are candidates for investigation, not proven outliers.
     */
    public fun robustHeading(points:List<ControlPoint>,cutoffM:Double,maxIterations:Int=50):RobustCalibration {
        require(cutoffM.isFinite()&&cutoffM>0&&maxIterations in 1..1000)
        var multipliers=DoubleArray(points.size){1.0}
        var fit=ControlPointCalibration.fitHeading(points)
        for(iter in 1..maxIterations) {
            val residual=ControlPointCalibration.evaluate(fit.transform,points)
            val next=DoubleArray(points.size){i-> val d=residual.residuals[i].spatialM;if(d<=cutoffM)1.0 else cutoffM/d}
            val changed=next.indices.maxOf{abs(next[it]-multipliers[it])}
            multipliers=next
            fit=ControlPointCalibration.fitHeading(points.mapIndexed{i,p->ControlPoint(p.id,p.source,p.target,p.weight*next[i])})
            if(changed<1e-8)return RobustCalibration(CalibrationFit(fit.transform,ControlPointCalibration.evaluate(fit.transform,points)),multipliers,true,iter)
        }
        return RobustCalibration(CalibrationFit(fit.transform,ControlPointCalibration.evaluate(fit.transform,points)),multipliers,false,maxIterations)
    }
}
