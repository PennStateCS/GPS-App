package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity
import io.github.pennstatecs.geokit.validation.LatLonValidation

/** Stateless gates shared by observation capture and diagnostic reporting. Freshness and
 * receiver-specific reference admission remain separate, stateful gates. */
public object CaptureAdmission {
    public enum class Rejection { POSITION, RTK, CORRECTIONS, HEIGHT, VERTICAL_ACCURACY }

    public fun rejection(fix: Fix, policy: AveragingPolicy): Rejection? = when {
        !LatLonValidation.isValidLatitude(fix.latDeg) || !LatLonValidation.isValidLongitude(fix.lonDeg) -> Rejection.POSITION
        !fix.rtkStatus.meetsOrExceeds(policy.requiredMinStatus) -> Rejection.RTK
        policy.requiresFreshCorrections && fix.diffAgeS?.let { it.isFinite() && it >= 0 && it <= policy.maxDiffAgeSec } != true -> Rejection.CORRECTIONS
        VerticalAccuracyValidity.isInvalid(fix) -> Rejection.VERTICAL_ACCURACY
        fix.altEllipsoidalM?.isFinite() != true -> Rejection.HEIGHT
        else -> null
    }
}
