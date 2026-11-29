package io.github.pennstatecs.geokit.gnss.model

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyStatus
import io.github.pennstatecs.geokit.validation.LatLonValidation
import java.time.Duration

/** Same-device observation enrichment. Caller must establish common receiver and frame.
 * Never replaces position, timestamp, or already reported measurements.
 */
public object InternalFixEnrichment {
    public fun enrich(primary: Fix, supplemental: Fix, maxEpochGapMs: Long,
        maxPositionGapM: Double): Fix {
        require(maxEpochGapMs >= 0 && maxPositionGapM.isFinite() && maxPositionGapM >= 0)
        if (primary.provider != Provider.INTERNAL || supplemental.provider != Provider.INTERNAL) return primary
        if (primary.provenance?.outputDatum != supplemental.provenance?.outputDatum ||
            primary.provenance?.sourceDatum != supplemental.provenance?.sourceDatum) return primary
        if (Duration.between(primary.timeUtc,supplemental.timeUtc).abs() > Duration.ofMillis(maxEpochGapMs)) return primary
        if (!LatLonValidation.isValidLatitude(primary.latDeg) || !LatLonValidation.isValidLongitude(primary.lonDeg) ||
            !LatLonValidation.isValidLatitude(supplemental.latDeg) || !LatLonValidation.isValidLongitude(supplemental.lonDeg)) return primary
        val gap = Geodesic.distanceM(primary.latDeg,primary.lonDeg,supplemental.latDeg,supplemental.lonDeg)
        if (!gap.isFinite() || gap > maxPositionGapM) return primary
        val verticalUsable = !VerticalAccuracyValidity.isInvalid(primary) &&
            !VerticalAccuracyValidity.isInvalid(supplemental)
        val h = supplemental.altEllipsoidalM
        val msl = primary.altMslM
        val separation = if (h != null && msl != null) h - msl else null
        val fillHeight = verticalUsable && primary.altEllipsoidalM == null &&
            primary.geoidSeparationM == null && h?.isFinite() == true && separation?.isFinite() == true
        return primary.copy(
            altEllipsoidalM = if (fillHeight) h else primary.altEllipsoidalM,
            geoidSeparationM = if (fillHeight) separation else primary.geoidSeparationM,
            hAccM = primary.hAccM ?: supplemental.hAccM?.takeIf { it.isFinite() && it > 0 },
            vAccM = primary.vAccM ?: supplemental.vAccM?.takeIf {
                verticalUsable && VerticalAccuracyValidity.classify(it) == VerticalAccuracyStatus.VALID
            }
        )
    }
}
