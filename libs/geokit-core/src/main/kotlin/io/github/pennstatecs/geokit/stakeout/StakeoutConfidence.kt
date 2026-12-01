package io.github.pennstatecs.geokit.stakeout

/** Geometric interpretation of a reported horizontal radius, not a probability or error bound.
 * Does not change navigation, tolerance, audio or arrival acceptance policy. */
public object StakeoutConfidence {
    public enum class Assessment { UNAVAILABLE, OUTSIDE_TOLERANCE, PROXIMITY_ONLY, RADIUS_EXTENDS_OUTSIDE, RADIUS_FITS }
    public fun assess(distanceM:Double?,toleranceM:Double,accuracyRadiusM:Double?,reported:Boolean):Assessment {
        if(distanceM==null || !distanceM.isFinite() || distanceM<0 || !toleranceM.isFinite() || toleranceM<=0)
            return Assessment.UNAVAILABLE
        if(distanceM>toleranceM)return Assessment.OUTSIDE_TOLERANCE
        if(!reported || accuracyRadiusM==null || !accuracyRadiusM.isFinite() || accuracyRadiusM<=0)
            return Assessment.PROXIMITY_ONLY
        return if(accuracyRadiusM<=toleranceM-distanceM)Assessment.RADIUS_FITS else Assessment.RADIUS_EXTENDS_OUTSIDE
    }
}
