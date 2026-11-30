package app.surrealar.coords

import io.github.pennstatecs.geokit.geoid.TimeDependentGeoid

import io.github.pennstatecs.geokit.convert.ConversionPipeline
import io.github.pennstatecs.geokit.convert.GeoidLookup
import io.github.pennstatecs.geokit.convert.HeightUnavailableReason
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.PipelineCoordinate
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.OutputDatum
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.SourcePosition as GeoSourcePosition

/**
 * Converts stored/received positions into the configured coordinate system. An adapter over
 * geokit-core's conversion components: it maps the app's
 * settings onto the library's neutral types (CoordinateSettingsMapping.kt) and the library result
 * back onto [ConvertedPosition]. Pure (no Android): the GEOID18 lookup is injected so it can be
 * unit-tested and loaded in the background on device. Output for the pre-Phase-2 settings is pinned by
 * CoordinateConverterGoldenTest.
 *
 * Heights from the global geoid models (H EGM2008 / H EGM96) are computed by GeoKit, never by the engine's
 * GEOID18 path: H = h - N(model), where h and the lookup position are the source expressed in
 * WGS84 (ITRF2014), i.e. the app's stored WGS84-as-ITRF2014 coordinates as they are (NAD83(2011)
 * sources are first transformed to it at their epoch). EGM2008/EGM96 are defined on WGS84; the
 * ITRF2014/WGS84 realisation difference is centimetres, which changes N by far less than a millimetre.
 * The height is that one subtraction, whatever the output frame (one geoid correction per height). A
 * model without data at the point gives no height with a reason, never a value from another model.
 *
 * GEOID2022 heights (BETA, only with the NSRS 2022 preview ON: [VerticalReference.GEOID2022]) are computed
 * by GeoKit as well: the source position and ellipsoidal height are transformed to ITRF2020
 * at the source's coordinate epoch through the verified [betaFrames] registry (identity for an ITRF2020 source),
 * N is GEOID2022's time-dependent undulation at that ITRF2020 position and epoch (NGS: SGEOID2022 at 2020.0
 * + DGEOID2022 * dt), and H = h(ITRF2020) - N: one subtraction. No GEOID2022 data at the point gives no
 * height with a reason, never EGM or GEOID18. A beta height saved while the preview is OFF is not used
 * ([CoordinateSystemSettings.forConversion]: the default receiver height is shown instead).
 *
 * @param geoidN GEOID18 undulation at a NAD83(2011) position (unchanged path).
 * @param globalGeoid the shared EGM2008/EGM96 instances (default [AppGeoidModels]); tests inject models.
 * @param geoid2022 the GEOID2022 (beta) lookup, resolved on first use (default [AppGeoidModels.geoid2022]).
 * NSRS 2022 beta horizontal outputs (Phase 4 WP X, preview ON only): a 2022 output datum
 * ([OutputDatum.NATRF2022] … [OutputDatum.MATRF2022], Latitude / Longitude) or SPCS2022
 * ([HorizontalSystem.SPCS2022]). The source is transformed to the target frame (the datum's frame, or the
 * zone's own frame, never NAD83) at its coordinate epoch through [betaFrames]; SPCS2022 then projects that
 * frame position with the zone's [io.github.pennstatecs.geokit.crs.CrsDefinition.forward] (metres; shown in the
 * chosen unit, US survey feet as international feet). Heights are those of the vertical choice as for the
 * legacy outputs; only the ellipsoidal height is the target frame's. Preview OFF never reaches this path.
 *
 * @param frames verified transformations used for legacy conversion and global heights.
 * @param betaFrames the opt-in NSRS 2022 beta registry, used for beta coordinates and GEOID2022 heights.
 * @param spcs2022Zone resolves a saved SPCS2022 zone id (the service guards the main thread).
 */
class CoordinateConverter(
    geoidN: (latDeg: Double, lonDeg: Double) -> Double?,
    globalGeoid: (GeoidModelId) -> GeoidModel?,
    geoid2022: () -> TimeDependentGeoid?,
    frames: FrameTransformationRegistry,
    betaFrames: FrameTransformationRegistry = FrameTransformationRegistry.NSRS2022_BETA,
    private val spcs2022Zone: (String) -> Spcs2022ZoneLookup = { id ->
        Nsrs2022Registries.spcs2022Zone(id)?.let { Spcs2022ZoneLookup.Found(it) } ?: Spcs2022ZoneLookup.Unknown
    },
) {
    private val geoid2022Lookup: TimeDependentGeoid? by lazy(geoid2022)

    /**
     * GEOID18 lookup, injected EGM models, the shared GEOID2022 lookup and the default frame registry
     * (the Phase 2 signature, so `CoordinateConverter(geoidN) { id -> … }` keeps compiling).
     */
    constructor(geoidN: (latDeg: Double, lonDeg: Double) -> Double?, globalGeoid: (GeoidModelId) -> GeoidModel?) :
        this(geoidN, globalGeoid, { AppGeoidModels.geoid2022 }, FrameTransformationRegistry.DEFAULT)


    /**
     * GEOID18 lookup plus the shared [AppGeoidModels]. Kept as its own constructor so the existing
     * `CoordinateConverter { lat, lon -> … }` call sites keep compiling unchanged.
     */
    constructor(geoidN: (latDeg: Double, lonDeg: Double) -> Double?) : this(geoidN, AppGeoidModels::model)

    private val pipeline = ConversionPipeline(
        geoid18 = GeoidLookup { lat, lon -> geoidN(lat, lon) },
        frames = frames,
        betaFrames = betaFrames,
        globalModel = globalGeoid,
        geoid2022 = { geoid2022Lookup },
    )
    /**
     * One conversion: the displayed [position] and the GeoKit [result] it was mapped from (null only for a SPCS2022
     * zone that is loading / unknown, whose fallback carries its own result). Elevation details are mapped from the
     * same result ([elevation]), so position and details always come from one calculation.
     */
    class Detailed internal constructor(val position: ConvertedPosition, internal val result: PipelineCoordinate?)

    /** Converts the app's [SourcePosition] (see [toGeoSource]). */
    fun convert(src: SourcePosition, settings: CoordinateSystemSettings): ConvertedPosition =
        convert(src.toGeoSource(), settings)

    /** Converts GeoKit's source position into the configured coordinate system. */
    fun convert(src: GeoSourcePosition, settings: CoordinateSystemSettings): ConvertedPosition = convertDetailed(src, settings).position

    /** [convert] plus the result its elevation details are mapped from. */
    fun convertDetailed(src: SourcePosition, settings: CoordinateSystemSettings): Detailed = convertDetailed(src.toGeoSource(), settings)

    /** [convert] plus the result its elevation details are mapped from. */
    fun convertDetailed(src: GeoSourcePosition, settings: CoordinateSystemSettings): Detailed {
        val s = settings.forConversion()
        val beta = s.usesBetaHorizontal
        val zone = if (beta && s.horizontal == HorizontalSystem.SPCS2022) {
            when (val z = spcs2022Zone(s.spcs2022Zone.orEmpty())) {
                is Spcs2022ZoneLookup.Found -> z.definition
                Spcs2022ZoneLookup.Loading -> return convertDetailed(src, s.copy(horizontal = HorizontalSystem.GEOGRAPHIC, datum = OutputDatum.WGS84))
                    .let { Detailed(it.position.copy(systemNote = SPCS2022_LOADING), it.result) }
                Spcs2022ZoneLookup.Unknown -> return convertDetailed(src, s.copy(horizontal = HorizontalSystem.GEOGRAPHIC, datum = OutputDatum.WGS84))
                    .let { Detailed(it.position.copy(systemNote = "SPCS2022 zone ${s.spcs2022Zone} is not available"), it.result) }
            }
        } else null
        val model = s.vertical.globalGeoidModel()
        val result = pipeline.convert(src, s.toConversionRequest(zone))
        // The output unit is GeoKit's (SPCS2022 shows US survey feet as international feet).
        val unit = result.unit.toLinearUnit()
        // App display rule, kept bit for bit (Nsrs2022OutputTest): when SPCS2022 replaces the unit, a height that
        // is not the SPCS2022 frame's ellipsoidal height is first expressed in the chosen unit, then re-expressed
        // in the output unit (two roundings), as before the pipeline existed.
        val displayedHeight = if (unit != s.unit && s.vertical != VerticalReference.ELLIPSOIDAL)
            result.heightM?.let { unit.fromMeters(s.unit.fromMeters(it) * s.unit.metersPerUnit) }
        else result.height
        val base = ConvertedPosition(
            horizontal = s.horizontal, datum = result.beta?.let { checkNotNull(outputDatumOf2022(it.frame)) } ?: s.effectiveDatum, unit = unit,
            latDeg = result.latDeg, lonDeg = result.lonDeg,
            easting = result.easting, northing = result.northing,
            zoneLabel = zone?.let { Nsrs2022FrameLabels.zoneLabel(it) } ?: result.zoneLabel,
            vertical = s.vertical, height = displayedHeight,
            heightUnavailableReason = result.heightUnavailableReason?.description,
            outsideZone = result.outsideZone,
            verticalLabel = result.verticalDatumName ?: s.vertical.shortLabel,
            epochYear = if (beta || s.effectiveDatum == OutputDatum.ITRF2020) src.epochYear else null,
            frameNote = if (beta) Nsrs2022FrameLabels.note(spcs2022 = zone != null) else null,
        )
        if (s.vertical == VerticalReference.GEOID2022) {
            val g = checkNotNull(result.modelHeight).toAppHeight(GeoidModelId.GEOID2022, Geoid2022Labels.VERTICAL_LABEL)
            return Detailed(base.copy(
                heightUnavailableReason = g.reason,
                verticalLabel = Geoid2022Labels.VERTICAL_LABEL,
                heightModelNote = Geoid2022Labels.note(src.epochYear),
                heightLoading = g.loading,
            ), result)
        }
        if (model == null) return Detailed(base, result)
        val g = checkNotNull(result.modelHeight).toAppHeight(model, model.token)
        return Detailed(base.copy(
            heightUnavailableReason = g.reason,
            verticalLabel = g.label,
            heightLoading = g.loading,
        ), result)
    }

    private class HeightDisplay(val reason: String?, val label: String, val loading: Boolean = false)

    private fun ModelHeight.toAppHeight(id: GeoidModelId, label: String): HeightDisplay = when (this) {
        is ModelHeight.Value -> HeightDisplay(null, if (id == GeoidModelId.GEOID2022) label else verticalDatum)
        ModelHeight.MissingEllipsoidalHeight -> HeightDisplay(HeightUnavailableReason.NO_ELLIPSOIDAL_HEIGHT.description, label)
        ModelHeight.MissingModel -> HeightDisplay(
            if (id == GeoidModelId.GEOID2022) "GEOID2022 (beta) not available in this app" else "${id.token} not available in this app", label)
        is ModelHeight.GeoidUnavailable -> HeightDisplay(AppGeoidModels.unavailableText(id, result.reason), label,
            loading = result.reason == io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason.DATA_LOADING)
        is ModelHeight.FrameUnavailable -> HeightDisplay("no verified transformation to ITRF2020 (${result.explanation})", label)
    }
    /** Display-only height details of one conversion (one calculation for the position and its details). */
    fun elevation(src: SourcePosition, settings: CoordinateSystemSettings): ElevationDetail =
        convertDetailed(src, settings).let { elevation(src, settings, it) }

    /**
     * Height details of [d] (from [convertDetailed] of the same source and settings). [p] is the position as shown
     * (e.g. with a loading mark); its numbers must be [d]'s.
     */
    fun elevation(src: SourcePosition, settings: CoordinateSystemSettings, d: Detailed, p: ConvertedPosition = d.position): ElevationDetail =
        CoordinateElevationMapper.map(src.toGeoSource(), settings, p, d.result)

    /**
     * Compatibility form: height details shown with the position [p] (e.g. marked as loading). Converts once for the
     * numbers; prefer [convertDetailed] + [elevation] with the [Detailed] result when the position is converted anyway.
     */
    fun elevation(src: SourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition): ElevationDetail =
        elevation(src, settings, convertDetailed(src, settings), p)

    /** Map details from the exact same native conversion, including app loading annotations. */
    fun elevation(src: GeoSourcePosition, settings: CoordinateSystemSettings, d: Detailed,
        p: ConvertedPosition = d.position): ElevationDetail =
        CoordinateElevationMapper.map(src, settings, p, d.result)

    /** [elevation] for GeoKit's source position. */
    fun elevation(src: GeoSourcePosition, settings: CoordinateSystemSettings): ElevationDetail =
        convertDetailed(src, settings).let { CoordinateElevationMapper.map(src, settings, it.position, it.result) }

    private companion object {
        const val SPCS2022_LOADING = "SPCS2022 zone data is loading"
    }

}
