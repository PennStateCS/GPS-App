package io.github.pennstatecs.geokit.ar.accuracy

/**
 * Threshold-free checks on a localization accuracy estimate (an uncertainty: smaller is better), such as
 * ARCore's geospatial horizontal accuracy in metres or its yaw accuracy in degrees. The caller owns every
 * threshold, ratio and margin; this only makes sure an invalid estimate can never pass a gate or count as
 * an improvement.
 */
public object LocalizationAccuracy {

    /**
     * True when [accuracy] is a usable uncertainty: finite and not negative. NaN, ±infinity and negative
     * values (no estimate, or a broken one) are invalid.
     */
    public fun isValid(accuracy: Double): Boolean = accuracy.isFinite() && accuracy >= 0.0

    /** True when [accuracy] is valid and at most [limit]. False for an invalid estimate or a non-finite / negative [limit]. */
    public fun meets(accuracy: Double, limit: Double): Boolean =
        isValid(accuracy) && isValid(limit) && accuracy <= limit

    /**
     * True when [after] is a material improvement over [before]: both valid, `after ≤ before × maxRatio`
     * and `before − after ≥ minImprovement`. False when either estimate is invalid, or when [maxRatio] is not
     * finite or not positive, or [minImprovement] is not finite or negative (bad parameters never report an
     * improvement).
     */
    public fun isMaterialImprovement(
        before: Double,
        after: Double,
        maxRatio: Double,
        minImprovement: Double,
    ): Boolean {
        if (!isValid(before) || !isValid(after)) return false
        if (!maxRatio.isFinite() || maxRatio <= 0.0 || !isValid(minImprovement)) return false
        return after <= before * maxRatio && (before - after) >= minImprovement
    }
}
