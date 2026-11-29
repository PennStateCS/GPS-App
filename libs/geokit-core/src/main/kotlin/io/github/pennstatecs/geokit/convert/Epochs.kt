package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

/**
 * Coordinate-epoch entry points with plain `double` epochs, for Java callers. The Kotlin API takes the
 * [CoordinateEpoch] value class (e.g. [transformTo]), whose functions have mangled JVM names and cannot be called from
 * Java; these delegate to the same code, so there is one epoch representation and one transformation path.
 */
public object Epochs {

    /** The decimal-year coordinate epoch of a UTC instant in Unix epoch milliseconds (as [CoordinateEpoch.fromEpochMillis]). */
    @JvmStatic
    public fun decimalYearFromEpochMillis(epochMillis: Long): Double = CoordinateEpoch.fromEpochMillis(epochMillis).decimalYear

    /**
     * [position] (in [source]) expressed in [target] at the coordinate epoch [epochYear] (decimal year, finite), through
     * [frames] — exactly [GeodeticDatum.transformTo].
     */
    @JvmStatic
    @JvmOverloads
    public fun transform(
        source: GeodeticDatum, target: GeodeticDatum, position: GeodeticPosition, epochYear: Double,
        frames: FrameTransformationRegistry = FrameTransformationRegistry.DEFAULT,
    ): GeodeticPosition = source.transformTo(target, position, CoordinateEpoch(epochYear), frames)
}
