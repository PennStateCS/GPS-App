package io.github.pennstatecs.geokit.stakeout

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.convert.HeightComparison

/** Pure calculation in WGS84 plotting coordinates. No arrival policy changes, no observation
 * attribution, no time propagation. Confidence describes only the reported live radius. */
public object StakeoutCalculation {
    public class Result(public val measurement:Geodesic.InverseMeasurement,
        public val status:StakeoutStatus,public val confidence:StakeoutConfidence.Assessment,
        public val lowAccuracy:Boolean)
    public enum class CutFill { CUT, FILL, SAME_HEIGHT, UNAVAILABLE }
    public fun calculate(lat:Double,lon:Double,targetLat:Double,targetLon:Double,toleranceM:Double,
        accuracyM:Double?,reported:Boolean,warningAccuracyM:Double):Result {
        val m=Geodesic.inverseMeasurement(lat,lon,targetLat,targetLon)
        return Result(m,StakeoutGuidance.status(true,true,m.distanceM,toleranceM),
            StakeoutConfidence.assess(m.distanceM,toleranceM,accuracyM,reported),
            StakeoutGuidance.isLowAccuracy(accuracyM,warningAccuracyM))
    }
    public fun cutFill(deltaM:Double?):CutFill = when {
        deltaM==null || !deltaM.isFinite()->CutFill.UNAVAILABLE
        deltaM>0->CutFill.FILL
        deltaM<0->CutFill.CUT
        else->CutFill.SAME_HEIGHT
    }
    public fun vertical(current:HeightComparison.Height,target:HeightComparison.Height):HeightComparison.Result =
        HeightComparison.compare(current,target)
}
