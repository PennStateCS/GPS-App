package app.surrealar.coords

import io.github.pennstatecs.geokit.convert.BetaTarget
import io.github.pennstatecs.geokit.convert.ConversionPipeline
import io.github.pennstatecs.geokit.convert.ConversionRequest
import io.github.pennstatecs.geokit.convert.HeightOutput
import io.github.pennstatecs.geokit.convert.HorizontalOutput
import io.github.pennstatecs.geokit.convert.GeoidLookup
import io.github.pennstatecs.geokit.convert.HeightUnavailableReason
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.ModelHeightConverter
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.LinearUnit
import app.surrealar.settings.model.OutputDatum
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.CoordinateConverter as GeoConverter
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
    private val globalGeoid: (GeoidModelId) -> GeoidModel?,
    geoid2022: () -> TimeDependentGeoid?,
    private val frames: FrameTransformationRegistry,
    private val betaFrames: FrameTransformationRegistry = FrameTransformationRegistry.NSRS2022_BETA,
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

    private val engine = GeoConverter(GeoidLookup { lat, lon -> geoidN(lat, lon) }, frames)
    private val globalHeights = ModelHeightConverter(frames)
    private val betaHeights = ModelHeightConverter(betaFrames)
    private val elevationMapper = CoordinateElevationMapper(engine, globalHeights, betaHeights, globalGeoid) { geoid2022Lookup }
    private val pipeline = ConversionPipeline(
        geoid18 = GeoidLookup { lat, lon -> geoidN(lat, lon) },
        frames = frames,
        betaFrames = betaFrames,
        globalModel = globalGeoid,
        geoid2022 = { geoid2022Lookup },
    )

    /** Converts the app's [SourcePosition] (see [toGeoSource]). */
    fun convert(src: SourcePosition, settings: CoordinateSystemSettings): ConvertedPosition =
        convert(src.toGeoSource(), settings)

    /** Converts GeoKit's source position into the configured coordinate system. */
    fun convert(src: GeoSourcePosition, settings: CoordinateSystemSettings): ConvertedPosition {
        val s = settings.forConversion()
        val beta = s.nsrs2022Preview && (s.horizontal == HorizontalSystem.SPCS2022 || s.datum.isBeta)
        val zone = if (beta && s.horizontal == HorizontalSystem.SPCS2022) {
            when (val z = spcs2022Zone(s.spcs2022Zone.orEmpty())) {
                is Spcs2022ZoneLookup.Found -> z.definition
                Spcs2022ZoneLookup.Loading -> return convert(src, s.copy(horizontal = HorizontalSystem.GEOGRAPHIC, datum = OutputDatum.WGS84))
                    .copy(systemNote = SPCS2022_LOADING)
                Spcs2022ZoneLookup.Unknown -> return convert(src, s.copy(horizontal = HorizontalSystem.GEOGRAPHIC, datum = OutputDatum.WGS84))
                    .copy(systemNote = "SPCS2022 zone ${s.spcs2022Zone} is not available")
            }
        } else null
        val output = s.toOutputSystem()
        val model = s.vertical.globalGeoidModel()
        val height = when {
            s.vertical == VerticalReference.GEOID2022 -> HeightOutput.Geoid2022
            model != null -> HeightOutput.Global(model)
            else -> HeightOutput.Legacy(output.vertical)
        }
        val horizontal = if (beta) {
            val target = if (zone != null) BetaTarget.StatePlane(zone)
                else BetaTarget.Geographic(checkNotNull(s.datum.frame2022) { "${s.datum} is not a 2022 frame" })
            HorizontalOutput.Beta(target)
        } else HorizontalOutput.Legacy(output.horizontal, output.datum)
        val result = pipeline.convert(src, ConversionRequest(horizontal, height, output.unit, s.nsrs2022Preview))
        val r = checkNotNull(result.legacy)
        val unit = if (zone != null && s.unit == LinearUnit.US_SURVEY_FEET) LinearUnit.INTERNATIONAL_FEET else s.unit
        // Preserve the existing two-step rounding when SPCS2022 changes a non-ellipsoidal height's unit.
        val displayedHeight = if (unit != s.unit && s.vertical != VerticalReference.ELLIPSOIDAL)
            result.heightM?.let { unit.fromMeters(s.unit.fromMeters(it) * s.unit.metersPerUnit) }
        else result.heightM?.let { unit.fromMeters(it) }
        val base = ConvertedPosition(
            horizontal = s.horizontal, datum = result.beta?.let { checkNotNull(outputDatumOf2022(it.frame)) } ?: s.effectiveDatum, unit = unit,
            latDeg = result.latDeg, lonDeg = result.lonDeg,
            easting = result.eastingM?.let { unit.fromMeters(it) }, northing = result.northingM?.let { unit.fromMeters(it) },
            zoneLabel = zone?.let { Nsrs2022FrameLabels.zoneLabel(it) } ?: r.zoneLabel,
            vertical = s.vertical, height = displayedHeight,
            heightUnavailableReason = result.heightUnavailableReason?.description,
            outsideZone = result.outsideZone,
            verticalLabel = r.verticalDatumName ?: s.vertical.shortLabel,
            epochYear = if (beta || s.effectiveDatum == OutputDatum.ITRF2020) src.epochYear else null,
            frameNote = if (beta) Nsrs2022FrameLabels.note(spcs2022 = zone != null) else null,
        )
        if (s.vertical == VerticalReference.GEOID2022) {
            val g = checkNotNull(result.modelHeight).toAppHeight(GeoidModelId.GEOID2022, Geoid2022Labels.VERTICAL_LABEL)
            return base.copy(
                heightUnavailableReason = g.reason,
                verticalLabel = Geoid2022Labels.VERTICAL_LABEL,
                heightModelNote = Geoid2022Labels.note(src.epochYear),
                heightLoading = g.loading,
            )
        }
        if (model == null) return base
        val g = checkNotNull(result.modelHeight).toAppHeight(model, model.token)
        return base.copy(
            heightUnavailableReason = g.reason,
            verticalLabel = g.label,
            heightLoading = g.loading,
        )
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
    /** Display-only height details for a converted position. */
    fun elevation(src: SourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition = convert(src, settings)): ElevationDetail =
        elevation(src.toGeoSource(), settings, p)

    /** [elevation] for GeoKit's source position. */
    fun elevation(src: GeoSourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition = convert(src, settings)): ElevationDetail =
        elevationMapper.map(src, settings, p)

    private companion object {
        const val SPCS2022_LOADING = "SPCS2022 zone data is loading"
    }

}
