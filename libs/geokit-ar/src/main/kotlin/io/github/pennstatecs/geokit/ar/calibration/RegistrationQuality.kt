package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.*

/** Conditional statistical diagnostics; relative weights are not GNSS inverse variances. */
public object RegistrationQuality {
    /** Engineering acceptance thresholds (fit/check RMS, per-point, heading-sigma and parameter-sigma
     *  limits); [enforce] makes them fail the registration rather than only warn. */
    public data class Criteria(
        val maxFitRmsM: Double = .10, val maxCheckRmsM: Double = .10,
        val maxCheckPointM: Double = .20, val minChecks: Int = 1,
        val maxHeadingSigmaDeg: Double = 1.0, val maxParameterSigmaM: Double = .10,
        val robustCutoffM: Double = .10, val enforce: Boolean = false
    ) {
        init {
            require(listOf(maxFitRmsM,maxCheckRmsM,maxCheckPointM,maxHeadingSigmaDeg,maxParameterSigmaM,robustCutoffM)
                .all { it.isFinite() && it > 0 })
            require(minChecks in 0..10000)
        }
    }
    /** Per-axis 1σ standard deviations, with horizontal and spatial magnitudes. */
    public data class Sigma(val east:Double,val north:Double,val up:Double) {
        public val horizontal: Double get()=hypot(east,north)
        public val spatial: Double get()=hypot(horizontal,up)
    }
    /** A control point's id and its propagated position [Sigma]. */
    public data class Sample(val id:String,val sigma:Sigma)
    /** Conditional registration uncertainty: anchor and centroid [Sigma], heading sigma, per-sample
     *  sigmas and the full parameter [CalibrationUncertainty]. Conditional on the fit, not field accuracy. */
    public data class Uncertainty(val anchor:Sigma,val centroid:Sigma,val headingDeg:Double?,
        val samples:List<Sample>,val covariance:CalibrationUncertainty)
    /** A leave-one-out check: the point id, its residual when excluded from the fit, and a reason if
     *  it could not be evaluated. */
    public data class HeldOut(val id:String,val residualM:Double?,val reason:String?)
    /** A per-parameter-set result: its [Uncertainty] (null if unavailable), leave-one-out [HeldOut]
     *  checks, and any failure messages. */
    public data class Solution(val uncertainty:Uncertainty?,val heldOut:List<HeldOut>,val failures:List<String>)
    /** A Huber-reweighted robust fit: the [CalibrationFit], independent-check report, per-point weight
     *  multipliers, convergence state, iteration count and failures. */
    public data class Robust(val fit:CalibrationFit,val check:ResidualReport?,val multipliers:Map<String,Double>,
        val converged:Boolean,val iterations:Int,val failures:List<String>)
    /** The full quality result: the [Criteria] used, translation and heading [Solution]s, and the
     *  [Robust] fit (or why it was unavailable). */
    public data class Result(val criteria:Criteria,val translation:Solution?,val heading:Solution?,
        val robust:Robust?,val robustUnavailable:String?)

    private fun sigma(c:io.github.pennstatecs.geokit.accuracy.CartesianCovariance)=
        Sigma(sqrt(c.xx),sqrt(c.yy),sqrt(c.zz))
    public fun at(u:Uncertainty,p:CalibrationPoint): Sigma =sigma(u.covariance.propagated(p))

    public fun failures(criteria:Criteria,fit:CalibrationFit,check:ResidualReport?,uncertainty:Uncertainty?,
        heading:Boolean,converged:Boolean=true):List<String> = buildList {
        if(fit.fitResiduals.spatialRmsM>criteria.maxFitRmsM)add("Fit 3D RMS exceeds limit")
        if((check?.residuals?.size ?: 0)<criteria.minChecks)add("Too few independent checks")
        if(check!=null && check.spatialRmsM>criteria.maxCheckRmsM)add("Check 3D RMS exceeds limit")
        if(check!=null && check.maxSpatialM>criteria.maxCheckPointM)add("Maximum check error exceeds limit")
        if(uncertainty==null)add("Conditional uncertainty unavailable")
        else {
            if(uncertainty.anchor.spatial>criteria.maxParameterSigmaM ||
                uncertainty.samples.any { it.sigma.spatial>criteria.maxParameterSigmaM })
                add("Propagated parameter uncertainty exceeds limit")
            if(heading && (uncertainty.headingDeg ?: Double.POSITIVE_INFINITY)>criteria.maxHeadingSigmaDeg)
                add("Heading standard deviation exceeds limit")
        }
        if(!converged)add("Robust fit did not converge")
    }

    public fun calculate(fit:List<ControlPoint>,check:List<ControlPoint>,translation:CalibrationFit?,
        heading:CalibrationFit?,minRadius:Double,criteria:Criteria):Result {
        require(minRadius.isFinite() && minRadius>0)
        requireIndependentControlIds(fit,check)
        fun evaluate(t:HeadingTransform)=if(check.isEmpty())null else ControlPointCalibration.evaluate(t,check)
        fun uncertainty(solution:CalibrationFit,isHeading:Boolean):Uncertainty? = try {
            CalibrationDiagnostics.uncertaintyForFit(fit,solution,isHeading,absoluteWeights=false)?.let { u ->
                val matrix=u.centredParameterCovariance()
                Uncertainty(sigma(u.propagated(CalibrationPoint(0.0,0.0,0.0))),
                    sigma(u.propagated(u.centroid)),
                    if(isHeading)Math.toDegrees(sqrt(max(0.0,matrix[15])))else null,
                    (fit+check).map { Sample(it.id,sigma(u.propagated(it.source))) },u)
            }
        } catch (_:IllegalArgumentException) { null }
        // WeightedLeastSquares.estimatedParameterCovariance signals a non-representable
        // covariance with checkNotNull/check, i.e. IllegalStateException. Treat it as
        // "no conditional uncertainty" rather than letting it reach the AR fragment.
        catch (_:IllegalStateException) { null }
        // Apply the same geometry floor to held-out fits; cap quadratic work.
        fun heldOut(isHeading:Boolean):List<HeldOut> {
            if(fit.size<2)return fit.map { HeldOut(it.id,null,"No remaining controls") }
            if(fit.size>128)return emptyList()
            return CalibrationDiagnostics.leaveOneOutWithBaseline(fit,isHeading,minRadius).map { v ->
                HeldOut(v.id,v.residual?.spatialM,v.unavailableReason)
            }
        }
        fun solution(f:CalibrationFit?,isHeading:Boolean):Solution?=f?.let {
            val u=uncertainty(it,isHeading)
            Solution(u,heldOut(isHeading),failures(criteria,it,evaluate(it.transform),u,isHeading))
        }
        var unavailable:String?=null
        val robust=if(heading==null || fit.size<3) {
            unavailable="Robust heading requires at least three fit controls and valid heading geometry";null
        } else try {
            // The initial fit and every normalized reweighted fit enforce this same floor.
            val r=CalibrationDiagnostics.robustHeadingWithBaseline(fit,criteria.robustCutoffM,50,minRadius)
            val weights=r.weightMultipliers()
            val checks=evaluate(r.fit.transform)
            // Ordinary least-squares covariance is not valid for a robust M-estimator.
            Robust(r.fit,checks,fit.mapIndexed { i,p -> p.id to weights[i] }.toMap(),
                r.converged,r.iterations,failures(criteria,r.fit,checks,null,true,r.converged))
        } catch(e:IllegalArgumentException){unavailable="Robust fit unavailable: "+(e.message ?: "invalid geometry");null}
        return Result(criteria,solution(translation,false),solution(heading,true),robust,unavailable)
    }
}
