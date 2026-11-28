package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

/**
 * [position], given in this datum, expressed in [target] at the coordinate [epoch] through the verified
 * chain of [frames]. This is the datum step [CoordinateConverter] uses (and the one path for stored
 * positions): a position already in [target]'s coordinates (same datum, or a labelling alias of the same
 * frame) is returned as the same instance, never shifted twice. With [FrameTransformationRegistry.DEFAULT],
 * NAD83(2011) → WGS84 (ITRF2014) is exactly `Itrf2014ToNad83.inverse(position, epoch.decimalYear)`.
 *
 * @throws IllegalStateException if [frames] has no transformation between the two datums (never with
 *   [FrameTransformationRegistry.DEFAULT]: its datums are all connected by verified transformations).
 */
public fun GeodeticDatum.transformTo(
    target: GeodeticDatum,
    position: GeodeticPosition,
    epoch: CoordinateEpoch,
    frames: FrameTransformationRegistry = FrameTransformationRegistry.DEFAULT,
): GeodeticPosition =
    if (target.frame.coordinatesFrame == frame.coordinatesFrame) position
    else when (val t = frames.find(frame, target.frame, epoch)) {
        is FrameTransformationLookup.Available -> t.apply(position)
        is FrameTransformationLookup.Unavailable ->
            throw IllegalStateException("${t.source} → ${t.target}: ${t.reason}: ${t.explanation}")
    }
