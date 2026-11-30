package app.surrealar.coords

import io.github.pennstatecs.geokit.convert.Epsg
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.transformTo
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import app.surrealar.domain.model.validCoordinateEpochOrNull

/** EPSG codes recorded in Coordinate.crsEpsg for the datum of stored lat/lon/height. */
object StoredDatum {
    const val WGS84_3D = Epsg.WGS84_3D
    const val WGS84_2D = Epsg.WGS84_2D
    const val NAD83_2011_3D = Epsg.NAD83_2011_3D
    const val NAD83_2011_2D = Epsg.NAD83_2011_2D

    const val ITRF2020_3D = Epsg.ITRF2020_3D
    const val ITRF2020_2D = Epsg.ITRF2020_2D

    fun isNad83(epsg: Int?) = Epsg.isNad83_2011(epsg)

    /** True for a point stored in ITRF2020 (EPSG 9989/9990). Captures never store it today (imports could). */
    fun isItrf2020(epsg: Int?) = epsg == ITRF2020_3D || epsg == ITRF2020_2D

    /**
     * Datum of stored lat/lon/height for conversions: 6318/6319 → NAD83(2011), 9989/9990 → ITRF2020,
     * everything else (4326/4979, null, unknown codes) → WGS84 (ITRF2014), the historical default.
     */
    fun geodeticDatum(epsg: Int?): GeodeticDatum = GeodeticDatum.fromEpsg(epsg) ?: GeodeticDatum.WGS84_ITRF2014

    /** Explicit provenance, unlike the legacy display fallback. */
    fun knownDatum(epsg: Int?): GeodeticDatum? = GeodeticDatum.fromEpsg(epsg)

    /** True only for known EPSG and an explicit, compatible frame token. */
    fun hasConsistentFrame(epsg: Int?, sourceFrame: String?): Boolean {
        val datum = knownDatum(epsg) ?: return false
        val frame = ReferenceFrame.fromId(sourceFrame) ?: return false
        return datum.frame.coordinatesFrame == frame.coordinatesFrame
    }

    /** Prefer recorded coordinate epoch, falling back to capture time only for legacy display. */
    fun resolvedEpoch(epoch: Double?, timestamp: Long): CoordinateEpoch =
        validCoordinateEpochOrNull(epoch)?.let(::CoordinateEpoch) ?: CoordinateEpoch.fromEpochMillis(timestamp)

    /** A separate geographic position for plotting, without modifying the stored record. */
    fun plottedPosition(epsg: Int?, lat: Double, lon: Double, height: Double,
        epoch: Double?, timestamp: Long): GeodeticPosition {
        val datum = geodeticDatum(epsg)
        if (datum == GeodeticDatum.WGS84_ITRF2014) return GeodeticPosition(lat,lon,height)
        val knownHeight = height.isFinite()
        val result = datum.transformTo(GeodeticDatum.WGS84_ITRF2014,
            GeodeticPosition(lat,lon,if (knownHeight) height else 0.0),resolvedEpoch(epoch,timestamp))
        return if (knownHeight) result else GeodeticPosition(result.latDeg,result.lonDeg,Double.NaN)
    }

    /** Plotting boundary for original domain records. Unknown heights remain unknown. */
    fun plot(c: app.surrealar.domain.model.Coordinate): GeodeticPosition =
        plottedPosition(c.crsEpsg,c.latitude,c.longitude,c.altitude,c.coordinateEpoch,c.timestamp)

    /** Plotting boundary for original Room records. */
    fun plot(c: app.surrealar.data.local.entity.CoordinateEntity): GeodeticPosition =
        plottedPosition(c.crsEpsg,c.latitude,c.longitude,c.altitude,c.coordinateEpoch,c.timestamp)

    /** Short label of the stored datum for display: "NAD83", "ITRF2020" or "WGS84". */
    fun label(epsg: Int?): String = when (geodeticDatum(epsg)) {
        GeodeticDatum.NAD83_2011 -> "NAD83"
        GeodeticDatum.ITRF2020 -> "ITRF2020"
        GeodeticDatum.WGS84_ITRF2014 -> "WGS84"
    }
}
