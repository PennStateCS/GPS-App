package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import kotlin.math.*

/** Linearized uncertainty of a heading/translation fit. Parameter order E,N,U,heading radians
 * (translation only: E,N,U). Conditional on exact source controls, independent isotropic target
 * errors, and the specified weights. Does not account for systematic error or AR drift.
 *
 * Internally the model is parameterised at the weighted source centroid [centroid] (target = R(h)(p − c) + s), which keeps
 * the arithmetic well conditioned far from the source origin (UTM / ECEF coordinates); [parameterCovariance] is that
 * covariance transformed exactly to the public parameterisation (translation at the source origin, t = s − R c), and
 * [propagated] uses the centred form directly. For large coordinate offsets the origin-referenced translation is almost
 * perfectly correlated with the heading and its joint confidence region is not reliable at first order; use
 * [centredParameterCovariance] (translation of the centroid) or [propagated] for points of interest.
 */
public class CalibrationUncertainty internal constructor(
    public val transform: HeadingTransform, public val includesHeading: Boolean,
    centredCovariance: DoubleArray,
    /** Weighted source centroid at which the centred parameters are defined (zero for translation-only fits). */
    public val centroid: CalibrationPoint,
) {
    private val cc=centredCovariance.copyOf()
    private val n=if(includesHeading)4 else 3
    private val h=Math.toRadians(transform.headingDeg%360)

    /** Covariance of (translation at the source origin, heading): t = s − R(h) c, so dt = ds − (dR/dh · c) dh. */
    public fun parameterCovariance():DoubleArray {
        if(!includesHeading)return cc.copyOf()
        val m=Array(4){i->DoubleArray(4){j->if(i==j)1.0 else 0.0}}
        m[0][3]=-(-sin(h)*centroid.eastM+cos(h)*centroid.northM)
        m[1][3]=-(-cos(h)*centroid.eastM-sin(h)*centroid.northM)
        return DoubleArray(16){k->val i=k/4;val j=k%4
            (0..3).sumOf{a->(0..3).sumOf{b->m[i][a]*cc[a*4+b]*m[j][b]}}}
    }

    /** Covariance of (translation of the weighted source centroid — the target-frame position s of [centroid] —,
     * heading), in the same order. Well conditioned for any coordinate offset. */
    public fun centredParameterCovariance():DoubleArray=cc.copyOf()

    /** Parameter-only uncertainty at an arbitrary source point, in target ENU square metres. */
    public fun propagated(point:CalibrationPoint):CartesianCovariance {
        val local=CalibrationPoint(point.eastM-centroid.eastM,point.northM-centroid.northM,point.upM-centroid.upM)
        val j=calibrationJacobian(transform,local,includesHeading)
        fun element(a:Int,b:Int):Double=(0 until n).sumOf { k -> (0 until n).sumOf { l -> j[a][k]*cc[k*n+l]*j[b][l] } }
        val x=max(0.0,element(0,0));val y=max(0.0,element(1,1));val z=max(0.0,element(2,2))
        fun cross(a:Int,b:Int,d:Double,e:Double):Double {
            val bound=sqrt(d)*sqrt(e)
            return (element(a,b)*.5+element(b,a)*.5).coerceIn(-bound,bound)
        }
        return CartesianCovariance(x,y,z,cross(0,1,x,y),cross(0,2,x,z),cross(1,2,y,z))
    }
    /** Also propagates an independent source-point covariance, rotated into the target frame (R S Rᵀ) before it is
     * added. Never use for a point whose errors are correlated with the fit (e.g. one of its own controls). */
    public fun propagatedWithIndependentPoint(point:CalibrationPoint,source:CartesianCovariance):CartesianCovariance {
        val a=propagated(point)
        val b=source.transform(doubleArrayOf(cos(h),sin(h),0.0,-sin(h),cos(h),0.0,0.0,0.0,1.0))
        return CartesianCovariance(a.xx+b.xx,a.yy+b.yy,a.zz+b.zz,a.xy+b.xy,a.xz+b.xz,a.yz+b.yz)
    }
}

/** Derivative of the transformed point with respect to (tE, tN, tU[, heading radians]) at source point [p]. */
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
        return uncertaintyForFit(points, f, heading, absoluteWeights)
    }

    /** Linearize at the exact accepted ordinary least-squares fit, without refitting at another geometry floor. */
    internal fun uncertaintyForFit(points:List<ControlPoint>,f:CalibrationFit,heading:Boolean,
        absoluteWeights:Boolean):CalibrationUncertainty? {
        val c=if(heading)weightedCentroid(points) else CalibrationPoint(0.0,0.0,0.0)
        // Relative weights may be rescaled without changing the fit or covariance.
        // Absolute weights retain their physical inverse-variance meaning.
        val maxWeight=if(absoluteWeights)1.0 else points.maxOf { it.weight }
        val rows=ArrayList<DoubleArray>();val obs=ArrayList<Double>();val w=ArrayList<Double>()
        for(p in points) {
            val q=f.transform.apply(p.source)
            val local=CalibrationPoint(p.source.eastM-c.eastM,p.source.northM-c.northM,p.source.upM-c.upM)
            rows.addAll(calibrationJacobian(f.transform,local,heading))
            obs.add(p.target.eastM-q.eastM);obs.add(p.target.northM-q.northM);obs.add(p.target.upM-q.upM)
            val weight=p.weight/maxWeight
            require(weight.isFinite() && weight>0) { "Unrepresentable relative control weight" }
            repeat(3){w.add(weight)}
        }
        val ls=WeightedLeastSquares.solve(rows.toTypedArray(),obs.toDoubleArray(),w.toDoubleArray())
        val covariance=if(absoluteWeights)ls.knownVarianceCovariance() else ls.estimatedParameterCovariance()?:return null
        return CalibrationUncertainty(f.transform,heading,covariance,c)
    }

    /** Weighted source centroid, accumulated relative to the first control. */
    private fun weightedCentroid(points:List<ControlPoint>):CalibrationPoint {
        val max=points.maxOf{it.weight};val w=points.map{it.weight/max};val sum=w.sum();val o=points.first().source
        fun mean(axis:(CalibrationPoint)->Double)=axis(o)+points.indices.sumOf{w[it]/sum*(axis(points[it].source)-axis(o))}
        return CalibrationPoint(mean{it.eastM},mean{it.northM},mean{it.upM})
    }
    /** Each point is predicted by a fit that excludes it (the held-out control never enters its own fit). A held-out
     * fit that the remaining geometry cannot support ([InsufficientControlGeometryException]) is reported per point with
     * its reason; any other failure (invalid data, arithmetic overflow, a defect) propagates instead of being disguised as
     * insufficient geometry. Held-out residuals estimate how the fit generalises to that control; they are not
     * independent check points and not absolute accuracy.
     */
    public fun leaveOneOut(points:List<ControlPoint>,heading:Boolean):List<HeldOutControl> =
        leaveOneOutWithBaseline(points, heading, 0.01)

    /** Use the caller's geometry policy for each held-out fit, rather than fitting twice at different floors. */
    internal fun leaveOneOutWithBaseline(points:List<ControlPoint>,heading:Boolean,
        minBaselineM:Double):List<HeldOutControl> {
        require(minBaselineM.isFinite() && minBaselineM > 0.0)
        require(points.isNotEmpty()&&points.map{it.id}.toSet().size==points.size)
        return points.indices.map { i ->
            val p=points[i];val rest=points.filterIndexed{j,_->j!=i}
            if(rest.isEmpty()) return@map HeldOutControl(p.id,null,"No remaining controls")
            try {
                val f=if(heading)ControlPointCalibration.fitHeading(rest,minBaselineM) else ControlPointCalibration.fitTranslation(rest)
                HeldOutControl(p.id,ControlPointCalibration.evaluate(f.transform,listOf(p)).residuals.single(),null)
            } catch(e:InsufficientControlGeometryException){HeldOutControl(p.id,null,e.message?:"Insufficient control geometry")}
        }
    }
    /** Weighted population geometry (not sample covariance of GNSS observations). The principal direction comes from
     * the weighted 2×2 scatter; both principal spreads are then summed from the controls' projections onto that direction
     * and its normal, so the minor spread of a nearly collinear network does not suffer the cancellation of
     * (a + b − gap) / 2. Geometry metrics alone do not establish survey quality or observability of every model.
     */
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
        val theta=0.5*atan2(2*c,a-b);val ce=cos(theta);val sn=sin(theta)
        val major=points.indices.sumOf{w[it]/sum*(de[it]*ce+dn[it]*sn).pow(2)}
        val minor=points.indices.sumOf{w[it]/sum*(dn[it]*ce-de[it]*sn).pow(2)}
        require(major.isFinite()&&minor.isFinite())
        return ControlGeometry(points.size,sqrt(a+b),sqrt(max(major,minor)),sqrt(min(major,minor)))
    }
    /** Huber IRLS with caller-specified residual cutoff in metres: minimises Σ wᵢ ρ(|rᵢ|) with ρ the Huber loss on each
     * control's spatial residual norm (not per component). Multipliers are min(1, cutoff / |rᵢ|), floored at
     * [Double.MIN_VALUE] relative to the original weight so a gross residual cannot underflow a weight to zero. Stops
     * when the multipliers change by less than 1e-8 (the fit is a deterministic function of the multipliers). No point
     * is deleted; multipliers below one mark candidates for investigation, not proven outliers. Like any M-estimator
     * started from the least-squares fit, it can miss high-leverage outliers and converge to a local optimum; a
     * reweighted geometry that can no longer determine the heading throws [InsufficientControlGeometryException].
     */
    public fun robustHeading(points:List<ControlPoint>,cutoffM:Double,maxIterations:Int=50):RobustCalibration =
        robustHeadingWithBaseline(points, cutoffM, maxIterations, 0.01)

    /** Apply the same caller-specified observability floor to the initial fit and every IRLS refit. */
    internal fun robustHeadingWithBaseline(points:List<ControlPoint>,cutoffM:Double,maxIterations:Int,
        minBaselineM:Double):RobustCalibration {
        require(cutoffM.isFinite()&&cutoffM>0&&maxIterations in 1..1000)
        var multipliers=DoubleArray(points.size){1.0}
        var fit=ControlPointCalibration.fitHeading(points,minBaselineM)
        for(iter in 1..maxIterations) {
            val residual=ControlPointCalibration.evaluate(fit.transform,points)
            val next=DoubleArray(points.size){i-> val d=residual.residuals[i].spatialM;if(d<=cutoffM)1.0 else cutoffM/d}
            val changed=next.indices.maxOf{abs(next[it]-multipliers[it])}
            multipliers=next
            val maxWeight=points.maxOf{it.weight}
            fit=ControlPointCalibration.fitHeading(points.mapIndexed{i,p->ControlPoint(p.id,p.source,p.target,max(p.weight/maxWeight*next[i],Double.MIN_VALUE))},minBaselineM)
            if(changed<1e-8)return RobustCalibration(CalibrationFit(fit.transform,ControlPointCalibration.evaluate(fit.transform,points)),multipliers,true,iter)
        }
        return RobustCalibration(CalibrationFit(fit.transform,ControlPointCalibration.evaluate(fit.transform,points)),multipliers,false,maxIterations)
    }
}
