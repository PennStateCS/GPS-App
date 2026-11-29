package io.github.pennstatecs.geokit.gnss.datum

import io.github.pennstatecs.geokit.datum.Itrf2014ToNad83
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.FixProvenance

/**
 * Datum a receiver's position output is expressed in.
 *
 * A receiver on a local base or PPP outputs ITRF2014 (treated as WGS84); a receiver on an RTK network
 * in the US usually outputs NAD83(2011), which sits ~1–1.5 m from WGS84.
 */
public enum class FixDatum {
    /** ITRF2014 / WGS84: no change is needed for a WGS84 consumer. */
    ITRF2014,

    /** NAD83(2011): converted to ITRF2014 / WGS84 with the inverse 14-parameter Helmert. */
    NAD83_2011,
}

/**
 * Normalises receiver output to WGS84 (ITRF2014) as it enters a GNSS feed.
 *
 * Map SDKs, ARCore Geospatial, Android mock locations and stored captures all work in WGS84, so a
 * feed converts NAD83(2011) output once and every consumer agrees. Converting back to NAD83(2011) for
 * display ([Itrf2014ToNad83.forward] at the same epoch) round-trips to < 0.1 mm, so NAD83 values shown
 * to the user still equal what the receiver output.
 *
 * Epoch: the decimal year of the fix's own [Fix.timeUtc].
 *
 * Heights: the ellipsoidal height is transformed with the position (null stays null). The receiver's
 * MSL height is an orthometric value from its own geoid model and is left as reported; the geoid
 * separation is recomputed so `altEllipsoidal = altMsl + N` still holds.
 */
public object FixDatumNormalizer {

    /** Identity recorded for the NAD83(2011) → WGS84 step ([FixProvenance.transformation]). */
    public const val NAD83_TO_WGS84: String = "ITRF2014 to NAD83(2011) (1), inverse (14-parameter Helmert)"

    /**
     * Normalises [fix] (output in [sourceDatum]) to WGS84 (ITRF2014) exactly like [toWgs84], and records the provenance
     * on the result: source and output datum, the coordinate epoch and the transformation used. Normalising twice is a
     * caller error: a fix that already carries a normalisation throws [IllegalArgumentException] (it would otherwise be
     * shifted again). Other provenance (arrival time) is kept.
     */
    public fun normalize(fix: Fix, sourceDatum: FixDatum): Fix {
        require(fix.provenance?.normalized != true) {
            "Fix already normalised from ${fix.provenance?.sourceDatum} to ${fix.provenance?.outputDatum}"
        }
        val out = when (sourceDatum) {
            FixDatum.ITRF2014 -> fix
            FixDatum.NAD83_2011 -> transformNad83(fix)
        }
        val transformed = sourceDatum == FixDatum.NAD83_2011
        return out.copy(provenance = (fix.provenance ?: FixProvenance()).copy(
            sourceDatum = sourceDatum,
            outputDatum = FixDatum.ITRF2014,
            coordinateEpochYear = if (transformed) Itrf2014ToNad83.decimalYear(fix.timeUtc.toEpochMilli()) else null,
            transformation = if (transformed) NAD83_TO_WGS84 else null,
        ))
    }

    /**
     * Returns [fix] expressed in WGS84 (ITRF2014), with normalization provenance.
     * Delegates to [normalize] and refuses already-normalized fixes.
     */
    public fun toWgs84(fix: Fix, datum: FixDatum): Fix = normalize(fix, datum)

    /** Converts a NAD83(2011) [fix] to WGS84 (ITRF2014) at the fix's epoch. */
    public fun nad83ToWgs84(fix: Fix): Fix = normalize(fix, FixDatum.NAD83_2011)

    private fun transformNad83(fix: Fix): Fix {
        val epoch = Itrf2014ToNad83.decimalYear(fix.timeUtc.toEpochMilli())
        // Height barely affects the horizontal result (< 0.1 mm per 400 m), so 0 is fine when absent.
        val src = GeodeticPosition(fix.latDeg, fix.lonDeg, fix.altEllipsoidalM ?: 0.0)
        val w = Itrf2014ToNad83.inverse(src, epoch)
        val ellH = fix.altEllipsoidalM?.let { w.heightM }
        val msl = fix.altMslM
        val sep = if (ellH != null && msl != null) ellH - msl else fix.geoidSeparationM
        return fix.copy(latDeg = w.latDeg, lonDeg = w.lonDeg, altEllipsoidalM = ellH, geoidSeparationM = sep)
    }
}
