package io.github.pennstatecs.geokit.ar.calibration

import java.util.Locale
import kotlin.math.*

/** Conditional parameter sensitivity and descriptive independent-check trends.
 * No model scale is fitted or applied by the registration solver here.
 */
internal object RegistrationSiteDiagnostics {
    private fun metres(v:Double)=String.format(Locale.US,"%.3f",v)

    /** First-order heading-only displacement at horizontal distance from the fit centroid.
     * This excludes translation uncertainty, survey observation errors and tracking drift.
     * It is not a confidence bound or a predicted physical placement error.
     */
    fun headingContributionM(headingSigmaDeg:Double,distanceM:Double):Double {
        require(headingSigmaDeg.isFinite() && headingSigmaDeg>=0 &&
            distanceM.isFinite() && distanceM>=0)
        return (distanceM*Math.toRadians(headingSigmaDeg)).also { require(it.isFinite()) }
    }

    fun uncertaintyWarnings(quality:RegistrationQuality.Result,fitCount:Int,
        sourceRadiusM:Double,check:List<ControlPoint>):List<String> = buildList {
        val heading=quality.heading ?: return@buildList
        val unavailable=heading.heldOut.count { it.residualM==null }
        if (unavailable>0)
            add("Heading: $unavailable of $fitCount held-out fits unavailable; control network depends on individual observations")
        if (fitCount>128 && heading.heldOut.isEmpty())
            add("Heading: held-out diagnostics skipped above 128 fit controls")
        val u=heading.uncertainty ?: return@buildList
        val sigma=u.headingDeg ?: return@buildList
        if (!sigma.isFinite() || sigma<0) return@buildList
        val at100=runCatching { headingContributionM(sigma,100.0) }.getOrNull()
        val at1000=runCatching { headingContributionM(sigma,1000.0) }.getOrNull()
        if (at100!=null && at1000!=null && at1000>quality.criteria.maxParameterSigmaM)
            add("Heading-only conditional 1-sigma displacement at 100 m: ${metres(at100)} m; at 1 km: ${metres(at1000)} m from fit centroid (not field accuracy)")
        if (sigma>quality.criteria.maxHeadingSigmaDeg)
            add("Heading: conditional angular uncertainty exceeds configured limit; inspect control spread and weights")
        val centroid=u.covariance.centroid
        var farthest:ControlPoint?=null
        var distance=0.0
        for (point in check) {
            val d=hypot(point.source.eastM-centroid.eastM,point.source.northM-centroid.northM)
            if (d.isFinite() && d>distance) {
                farthest=point
                distance=d
            }
        }
        if (farthest!=null && distance>sourceRadiusM) {
            val propagated=u.samples.firstOrNull { it.id==farthest.id }?.sigma?.spatial
            if (propagated!=null && propagated.isFinite() && propagated>quality.criteria.maxParameterSigmaM)
                add("Heading: farthest independent check is ${metres(distance)} m from fit centroid; conditional parameter 1-sigma spatial magnitude ${metres(propagated)} m exceeds configured limit (not field accuracy)")
        }
    }

    /** Least-squares isotropic horizontal residual slope in the corrected source frame.
     * Independent checks only, equal influence, with an intercept eliminated by centering.
     * Positive means residuals trend outward (survey larger than corrected model).
     * Pure common offset and pure infinitesimal tangential rotation have zero slope.
     * This is a descriptive association, not proof of unit/datum/scale error.
     */
    fun radialTrendPpm(transform:HeadingTransform,check:List<ControlPoint>,
        minRadiusM:Double):Double? {
        require(minRadiusM.isFinite() && minRadiusM>0)
        if(check.size<3) return null
        // Subtract the first source and target before rotation/centering to avoid
        // cancellation from large absolute coordinates or irrelevant translation.
        val origin=check.first()
        val angle=Math.toRadians(transform.headingDeg%360)
        val c=cos(angle);val s=sin(angle)
        val x=DoubleArray(check.size)
        val y=DoubleArray(check.size)
        val ex=DoubleArray(check.size)
        val ey=DoubleArray(check.size)
        for(i in check.indices) {
            val p=check[i]
            val e=p.source.eastM-origin.source.eastM
            val n=p.source.northM-origin.source.northM
            x[i]=c*e+s*n
            y[i]=-s*e+c*n
            ex[i]=(p.target.eastM-origin.target.eastM)-x[i]
            ey[i]=(p.target.northM-origin.target.northM)-y[i]
        }
        if(listOf(x,y,ex,ey).any { a -> a.any { !it.isFinite() } }) return null
        val scale=x.indices.maxOf { max(abs(x[it]),abs(y[it])) }
        if(scale<=0 || !scale.isFinite()) return null
        val errorScale=ex.indices.maxOf { max(abs(ex[it]),abs(ey[it])) }
        for(i in x.indices) { x[i]/=scale;y[i]/=scale }
        val mx=x.average();val my=y.average()
        val sum=x.indices.sumOf { (x[it]-mx).pow(2)+(y[it]-my).pow(2) }
        if(sum<=0 || scale*sqrt(sum/x.size)<minRadiusM) return null
        if(errorScale==0.0) return 0.0
        for(i in ex.indices) { ex[i]/=errorScale;ey[i]/=errorScale }
        val me=ex.average();val mn=ey.average()
        val dot=x.indices.sumOf { (x[it]-mx)*(ex[it]-me)+(y[it]-my)*(ey[it]-mn) }
        return ((dot/sum)*(errorScale/scale)*1e6).takeIf { it.isFinite() }
    }

    fun scaleWarning(label:String,transform:HeadingTransform,check:List<ControlPoint>,
        minRadiusM:Double,checkLimitM:Double):String? {
        val ppm=radialTrendPpm(transform,check,minRadiusM) ?: return null
        // Display only when the illustrative 100 m displacement exceeds the existing
        // check limit. This is not an acceptance rule or a fitted correction.
        val at100=abs(ppm)*1e-4
        if(!at100.isFinite() || at100<=checkLimitM) return null
        return "$label: independent-check radial trend ${String.format(Locale.US,"%+.1f",ppm)} ppm (survey relative to model); equivalent ${metres(at100)} m at 100 m if uniform scale; investigate, no scale applied"
    }
}
