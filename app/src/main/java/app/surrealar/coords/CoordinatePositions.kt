package app.surrealar.coords

import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.LinearUnit
import app.surrealar.settings.model.OutputDatum
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.GeodeticDatum

/**
 * A measured position as stored/received, plus what is needed to convert it correctly: the app's
 * compatibility shape of GeoKit's [io.github.pennstatecs.geokit.convert.SourcePosition] ([toGeoSource]).
 * It is kept (rather than aliased) because its constructor and `copy` take the historical `isNad83` and
 * `receiverMslM` parameters used across the app and pinned by CoordinateConverterGoldenTest; [isNad83] is
 * redundant with [datum] and checked against it. New code can pass GeoKit's type straight to
 * [CoordinateConverter.convert].
 */
data class SourcePosition(
    val latDeg: Double,
    val lonDeg: Double,
    /** Ellipsoidal height in the source datum, metres (null = unknown). */
    val ellipsoidalHeightM: Double?,
    /** Receiver-reported MSL height, metres (for VerticalReference.RECEIVER_MSL). */
    val receiverMslM: Double?,
    /** True if lat/lon/height are NAD83(2011); false = WGS84/ITRF2014 (or ITRF2020, see [datum]). */
    val isNad83: Boolean,
    /** Observation epoch as a decimal year (ITRF ⇄ NAD83 is time-dependent). */
    val epochYear: Double,
    /**
     * Datum of lat/lon/height. Defaults from [isNad83] (NAD83(2011) or WGS84 (ITRF2014)); stored points in
     * ITRF2020 pass [GeodeticDatum.ITRF2020] so they are transformed, never read as WGS84.
     */
    val datum: GeodeticDatum = if (isNad83) GeodeticDatum.NAD83_2011 else GeodeticDatum.WGS84_ITRF2014,
) {
    init {
        require(isNad83 == (datum == GeodeticDatum.NAD83_2011)) { "isNad83=$isNad83 contradicts datum $datum" }
    }
}

/**
 * The app's source position as GeoKit's (field for field; [SourcePosition.isNad83] is implied by the datum). A
 * non-finite stored height (legacy NaN altitudes) is unknown, i.e. null: GeoKit rejects NaN heights.
 */
fun SourcePosition.toGeoSource(): io.github.pennstatecs.geokit.convert.SourcePosition =
    io.github.pennstatecs.geokit.convert.SourcePosition(
        latDeg = latDeg, lonDeg = lonDeg,
        ellipsoidalHeightM = ellipsoidalHeightM?.takeIf { it.isFinite() }, receiverMslHeightM = receiverMslM?.takeIf { it.isFinite() },
        datum = datum,
        epochYear = epochYear,
    )

/** A position expressed in the user's chosen coordinate system. Lengths are in [unit]. */
data class ConvertedPosition(
    val horizontal: HorizontalSystem,
    val datum: OutputDatum,
    val unit: LinearUnit,
    /** Geographic output (degrees, in [datum]); also filled for grid systems for reference. */
    val latDeg: Double,
    val lonDeg: Double,
    /** Grid coordinates in [unit]; null for GEOGRAPHIC. */
    val easting: Double?,
    val northing: Double?,
    /** e.g. "SPCS 3701", "UTM 18N"; null for GEOGRAPHIC. */
    val zoneLabel: String?,
    val vertical: VerticalReference,
    /** Height in [unit] for [vertical]; null when unavailable (no height, outside GEOID18 grid…). */
    val height: Double?,
    /** Why [height] is null, when it is. */
    val heightUnavailableReason: String? = null,
    /** State Plane only: the position lies outside the selected zone's area of use (wrong zone?). */
    val outsideZone: Boolean = false,
    /**
     * Short height-datum label: "NAVD88" (or PRVD02/VIVD09 from GEOID18 in PR/VI), "EGM2008", "EGM96",
     * "h", "H rcvr".
     */
    val verticalLabel: String = vertical.shortLabel,
    /**
     * Coordinate epoch (decimal year) of an ITRF2020 output: the frame is time-dependent, so the
     * position is only meaningful with it. Null for the other datums (their labels are unchanged).
     */
    val epochYear: Double? = null,
    /**
     * Provenance of a beta model height, null otherwise (legacy outputs unchanged). GEOID2022:
     * "GEOID2022 (beta beta_v0a) epoch 2026.886" (model, NGS dataset version, epoch of N and of the ITRF2020
     * position); shown after [verticalLabel] in the system summary, details and the CSV System column.
     */
    val heightModelNote: String? = null,
    /**
     * True when [height] is null only because the height model's data is still loading (GEOID2022 / EGM packs
     * on the main thread, or the GEOID18 grid at start-up): screens show a loading state, never a stale or
     * substituted value, and refresh when [CoordinateSystemService.heightDataVersion] changes.
     */
    val heightLoading: Boolean = false,
    /**
     * Provenance of an NSRS 2022 beta horizontal output (Phase 4 WP X), null otherwise (legacy outputs unchanged):
     * the frame dataset ("EPP2022 beta 2025-06-16") and for SPCS2022 the zone dataset. Shown at the end of the
     * system summary and so in the CSV System column.
     */
    val frameNote: String? = null,
    /**
     * Why the configured beta system is not shown (e.g. "SPCS2022 zone data is loading"), null otherwise; the
     * position is then the labelled default it falls back to.
     */
    val systemNote: String? = null,
)

