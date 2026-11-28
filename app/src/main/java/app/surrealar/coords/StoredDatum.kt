package app.surrealar.coords

import io.github.pennstatecs.geokit.convert.Epsg
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.transformTo
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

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

    /** Short label of the stored datum for display: "NAD83", "ITRF2020" or "WGS84". */
    fun label(epsg: Int?): String = when (geodeticDatum(epsg)) {
        GeodeticDatum.NAD83_2011 -> "NAD83"
        GeodeticDatum.ITRF2020 -> "ITRF2020"
        GeodeticDatum.WGS84_ITRF2014 -> "WGS84"
    }

    /**
     * A stored point as WGS84 (ITRF2014) for placement on Google Maps / ARCore Geospatial, which work
     * in WGS84. Points already in WGS84 come back unchanged (the same instance); NAD83(2011) points
     * (imports, or captures from before the feed normalised receiver output) are transformed at
     * their capture epoch. Use for plotting only, not for re-saving over the stored record.
     *
     * ITRF2020 points (EPSG 9989/9990) are plotted as they are, like WGS84: ITRF2020 and ITRF2014 differ by
     * a few millimetres (EPSG Helmert: ~1.4 mm translations, 0.42 ppb), far below Maps/ARCore accuracy.
     * Conversions ([SourcePosition.datum]) apply the exact ITRF2020 → ITRF2014 step instead.
     */
    fun toWgs84(c: app.surrealar.domain.model.Coordinate): app.surrealar.domain.model.Coordinate {
        if (!isNad83(c.crsEpsg)) return c
        val w = nad83ToWgs84(c.latitude, c.longitude, c.altitude, c.timestamp)
        return c.copy(latitude = w.latDeg, longitude = w.lonDeg, altitude = w.heightM,
            crsEpsg = if (c.crsEpsg == NAD83_2011_2D) WGS84_2D else WGS84_3D)
    }

    /** [toWgs84] for the Room entity (AR loads entities directly). */
    fun toWgs84(e: app.surrealar.data.local.entity.CoordinateEntity): app.surrealar.data.local.entity.CoordinateEntity {
        if (!isNad83(e.crsEpsg)) return e
        val w = nad83ToWgs84(e.latitude, e.longitude, e.altitude, e.timestamp)
        return e.copy(latitude = w.latDeg, longitude = w.lonDeg, altitude = w.heightM,
            crsEpsg = if (e.crsEpsg == NAD83_2011_2D) WGS84_2D else WGS84_3D)
    }

    /**
     * The one datum step of the conversions (GeoKit's [transformTo] through the default verified registry):
     * NAD83(2011) → WGS84 (ITRF2014) is the reverse ITRF2014 ⇄ NAD83(2011) edge, i.e. exactly
     * Itrf2014ToNad83.inverse at the capture epoch (StoredEpochAndFrameTest pins it with delta 0).
     */
    private fun nad83ToWgs84(lat: Double, lon: Double, height: Double, timestamp: Long): GeodeticPosition =
        GeodeticDatum.NAD83_2011.transformTo(GeodeticDatum.WGS84_ITRF2014, GeodeticPosition(lat, lon, height),
            CoordinateEpoch.fromEpochMillis(timestamp))
}

