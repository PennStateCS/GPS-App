package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.crs.CrsDefinition
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.PlateFrame2022
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

/** An NSRS 2022 beta geographic frame or an operational SPCS2022 beta zone. */
public sealed interface BetaTarget {
    /** A geographic position in a 2022 plate-fixed frame. */
    public data class Geographic(val frame: ReferenceFrame) : BetaTarget

    /** An operational SPCS2022 definition, resolved by the caller's CRS registry. */
    public data class StatePlane(val zone: CrsDefinition) : BetaTarget
}

/** A beta horizontal position at [epochYear]. Grid coordinates and ellipsoidal height are in metres. */
public data class BetaCoordinate(
    val frame: ReferenceFrame,
    val epochYear: Double,
    val latDeg: Double,
    val lonDeg: Double,
    val ellipsoidalHeightM: Double?,
    val eastingM: Double?,
    val northingM: Double?,
    val outsideZone: Boolean,
    val transformationDatasets: List<String>,
    val zone: CrsDefinition?,
)

/** Converts to NSRS 2022 beta horizontal systems using explicitly injected verified transformations. */
internal class BetaCoordinateConverter(private val frames: FrameTransformationRegistry) {
    /**
     * Converts at the source coordinate epoch. No datum, zone, or beta transformation is substituted.
     * A missing ellipsoidal height is treated as zero for the horizontal transformation only.
     */
    public fun convert(source: SourcePosition, target: BetaTarget, allowBeta: Boolean): BetaCoordinate {
        require(allowBeta) { "NSRS 2022 requires explicit beta opt-in" }
        val zone = (target as? BetaTarget.StatePlane)?.zone
        if (zone != null) {
            require(zone.catalog == CrsCatalogId.SPCS2022 && zone.operational && zone.isBeta) {
                "${zone.id} is not an operational SPCS2022 beta zone"
            }
        }
        val frame = when (target) {
            is BetaTarget.Geographic -> target.frame
            is BetaTarget.StatePlane -> requireNotNull(target.zone.frame) { "${target.zone.id} has no frame" }
        }
        require(PlateFrame2022.entries.any { it.referenceFrame == frame }) { "$frame is not an NSRS 2022 frame" }
        val transform = when (val t = frames.find(source.datum.frame, frame, CoordinateEpoch(source.epochYear))) {
            is FrameTransformationLookup.Available -> t
            is FrameTransformationLookup.Unavailable ->
                throw IllegalStateException("no verified transformation to ${frame.displayName}: ${t.explanation}")
        }
        val p = transform.apply(GeodeticPosition(source.latDeg, source.lonDeg, source.ellipsoidalHeightM ?: 0.0))
        val grid = zone?.forward(p.latDeg, p.lonDeg)
        return BetaCoordinate(
            frame, source.epochYear, p.latDeg, p.lonDeg,
            source.ellipsoidalHeightM?.let { p.heightM }, grid?.first, grid?.second,
            zone != null && !zone.areaOfUse.contains(p.latDeg, p.lonDeg),
            transform.transformation.datasetVersions, zone,
        )
    }
}
