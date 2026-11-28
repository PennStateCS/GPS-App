package app.surrealar.coords

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.LinearUnit
import app.surrealar.settings.model.OutputDatum
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.LengthUnit
import io.github.pennstatecs.geokit.convert.OutputSystem
import io.github.pennstatecs.geokit.convert.TargetSystem
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.projection.SpcsZones
import io.github.pennstatecs.geokit.convert.VerticalReference as GeoVerticalReference

/*
 * Settings → Coordinates (persisted app enums) as geokit-core's neutral conversion types. The app
 * enums keep their prefKeys and labels; only the meaning is mapped here.
 */

fun LinearUnit.toLengthUnit(): LengthUnit = when (this) {
    LinearUnit.METERS -> LengthUnit.METRE
    LinearUnit.US_SURVEY_FEET -> LengthUnit.US_SURVEY_FOOT
    LinearUnit.INTERNATIONAL_FEET -> LengthUnit.INTERNATIONAL_FOOT
}

/** Inverse of [toLengthUnit]: the settings unit of a GeoKit result unit. */
fun LengthUnit.toLinearUnit(): LinearUnit = when (this) {
    LengthUnit.METRE -> LinearUnit.METERS
    LengthUnit.US_SURVEY_FOOT -> LinearUnit.US_SURVEY_FEET
    LengthUnit.INTERNATIONAL_FOOT -> LinearUnit.INTERNATIONAL_FEET
}

/**
 * The legacy geokit conversion engine's datum. NSRS 2022 beta frames use the separate beta conversion API;
 * [CoordinateSystemSettings.forConversion] / [toOutputSystem]
 * never hand one to the engine, so asking is a programming error (never a silent substitute).
 */
fun OutputDatum.toGeodeticDatum(): GeodeticDatum = when (this) {
    OutputDatum.WGS84 -> GeodeticDatum.WGS84_ITRF2014
    OutputDatum.NAD83_2011 -> GeodeticDatum.NAD83_2011
    OutputDatum.ITRF2020 -> GeodeticDatum.ITRF2020
    OutputDatum.NATRF2022, OutputDatum.PATRF2022, OutputDatum.CATRF2022, OutputDatum.MATRF2022 ->
        throw IllegalStateException("$label is computed by CoordinateConverter's NSRS 2022 beta path, not the legacy engine")
}

/**
 * The geokit vertical reference the engine computes. For the global-model heights ([globalGeoidModel]
 * non-null) the legacy engine is not asked for a model height: GeoKit computes
 * H = h − N(model) from the WGS84 (ITRF2014) ellipsoidal height, so this returns ELLIPSOIDAL only
 * as a placeholder that is always replaced (never a second geoid correction). The same holds for GEOID2022
 * (beta): H = h(ITRF2020) − N(GEOID2022), computed by GeoKit.
 */
fun VerticalReference.toGeoVerticalReference(): GeoVerticalReference = when (this) {
    VerticalReference.ELLIPSOIDAL -> GeoVerticalReference.ELLIPSOIDAL
    VerticalReference.NAVD88_GEOID18 -> GeoVerticalReference.GEOID18_ORTHOMETRIC
    VerticalReference.RECEIVER_MSL -> GeoVerticalReference.RECEIVER_MSL
    VerticalReference.EGM2008, VerticalReference.EGM96, VerticalReference.GEOID2022 -> GeoVerticalReference.ELLIPSOIDAL
}

/** The global geoid model of an orthometric-height choice (EGM2008 / EGM96), null for the others. */
fun VerticalReference.globalGeoidModel(): GeoidModelId? = when (this) {
    VerticalReference.EGM2008 -> GeoidModelId.EGM2008
    VerticalReference.EGM96 -> GeoidModelId.EGM96
    VerticalReference.ELLIPSOIDAL, VerticalReference.NAVD88_GEOID18, VerticalReference.RECEIVER_MSL,
    VerticalReference.GEOID2022 -> null
}

/**
 * The app-held geoid model whose data a height choice needs opened in the background: EGM2008 / EGM96
 * ([globalGeoidModel]) or GEOID2022 (beta, time-dependent, in ITRF2020);
 * null for the others (GEOID18 is loaded by [CoordinateSystemService] itself).
 */
fun VerticalReference.appGeoidModel(): GeoidModelId? =
    globalGeoidModel() ?: if (this == VerticalReference.GEOID2022) GeoidModelId.GEOID2022 else null

/**
 * The horizontal system to convert into ([CoordinateSystemSettings.effectiveHorizontal]). State Plane uses the
 * saved zone, or Pennsylvania North ([CoordinateSystemSettings.DEFAULT_SPCS_ZONE_EPSG]) if the saved EPSG is
 * not a known zone. SPCS2022 (beta) uses GeoKit's beta converter; the legacy engine is asked only for
 * the geographic position (and heights) it starts from.
 */
fun CoordinateSystemSettings.toTargetSystem(): TargetSystem = when (effectiveHorizontal) {
    HorizontalSystem.GEOGRAPHIC, HorizontalSystem.SPCS2022 -> TargetSystem.Geographic
    HorizontalSystem.UTM -> TargetSystem.UtmAuto
    HorizontalSystem.STATE_PLANE -> TargetSystem.StatePlane(
        if (SpcsZones.byEpsg(spcsZoneEpsg) != null) spcsZoneEpsg else CoordinateSystemSettings.DEFAULT_SPCS_ZONE_EPSG)
}

/** The full output system ([OutputSystem.effectiveDatum] agrees with [CoordinateSystemSettings.effectiveDatum]). */
fun CoordinateSystemSettings.toOutputSystem(): OutputSystem = OutputSystem(
    horizontal = toTargetSystem(),
    // A beta 2022 datum never reaches the engine (CoordinateConverter's beta path starts from WGS84 (ITRF2014)).
    datum = (if (datum.isBeta) OutputDatum.WGS84 else datum).toGeodeticDatum(),
    unit = unit.toLengthUnit(),
    vertical = vertical.toGeoVerticalReference(),
)
