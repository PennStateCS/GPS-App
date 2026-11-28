package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.TimeDependentGeoid

/** Horizontal choices accepted by [ConversionPipeline]. */
public sealed interface HorizontalOutput {
    /** Geographic, automatic UTM, or SPCS83; SPCS83 fixes the datum to NAD83(2011). */
    public data class Legacy(val system: TargetSystem, val datum: GeodeticDatum) : HorizontalOutput

    /** Explicitly opted-in NSRS 2022 beta geographic or SPCS2022 output. */
    public data class Beta(val target: BetaTarget) : HorizontalOutput
}

/** Height choices accepted by [ConversionPipeline]. */
public sealed interface HeightOutput {
    /** Ellipsoidal, GEOID18, or receiver-reported height. */
    public data class Legacy(val reference: VerticalReference) : HeightOutput

    /** EGM96 or EGM2008 orthometric height. */
    public data class Global(val model: GeoidModelId) : HeightOutput {
        init {
            require(model == GeoidModelId.EGM96 || model == GeoidModelId.EGM2008) { "Not a global EGM model: $model" }
        }
    }

    /** Time-dependent GEOID2022 orthometric height, a beta product. */
    public data object Geoid2022 : HeightOutput
}

/** Requested horizontal, height and units. Beta products require [allowBeta]. */
public data class ConversionRequest(
    val horizontal: HorizontalOutput,
    val height: HeightOutput,
    val unit: LengthUnit = LengthUnit.METRE,
    val allowBeta: Boolean = false,
)

/**
 * How the final height was obtained, in metres (one calculation: never re-derived from displayed or rounded values).
 * Null fields do not apply or are unavailable.
 *
 * @property ellipsoidalHeightM the ellipsoidal height h the final height is based on.
 * @property ellipsoidalFrame the reference frame of [ellipsoidalHeightM] (it can differ from the horizontal frame:
 *   GEOID18 uses the NAD83(2011) h, EGM models the WGS84 (ITRF2014) h, GEOID2022 the ITRF2020 h at the epoch).
 * @property undulationM the geoid undulation N used (H = h − N).
 * @property geoidModel the geoid model of [undulationM] (for GEOID2022 / EGM, [PipelineCoordinate.modelHeight] also
 *   carries the dataset info and typed availability).
 */
public data class HeightDetail(
    val ellipsoidalHeightM: Double?,
    val ellipsoidalFrame: ReferenceFrame?,
    val undulationM: Double?,
    val geoidModel: GeoidModelId?,
)

/**
 * Result of [ConversionPipeline]; all *M values are metres and the other lengths use [unit].
 *
 * Final values: [frame], [latDeg]/[lonDeg], [eastingM]/[northingM], [heightM] (and the unit views), [zoneLabel],
 * [verticalDatumName], [outsideZone], and the height's availability ([heightUnavailableReason] for legacy heights,
 * [modelHeight] for EGM / GEOID2022 heights). [epochYear] is the source's coordinate epoch, carried unchanged.
 *
 * [legacy] is the legacy-engine intermediate, kept for callers that need the legacy engine's own output: for beta
 * horizontal output it is a geographic WGS84 result, and for model heights its height is the intermediate
 * ellipsoidal height, not the requested model height. Its [ConvertedCoordinate.unit] is the requested unit, which
 * can differ from [unit] (SPCS2022 reports US survey feet as international feet). Do not read final values from it.
 *
 * @property zoneLabel the legacy grid zone ("UTM 18N", "SPCS 3701"); null for geographic and beta output (a beta
 *   SPCS2022 zone is in [beta]).
 * @property verticalDatumName vertical datum of a GEOID18 height (NAVD88, or PRVD02 / VIVD09 in PR / VI); null for
 *   other heights (model heights carry theirs in [modelHeight]).
 * @property heightDetail h, its frame, N and the geoid model behind the final height (see [HeightDetail]).
 */
public data class PipelineCoordinate(
    val frame: ReferenceFrame,
    val epochYear: Double,
    val latDeg: Double,
    val lonDeg: Double,
    val eastingM: Double?,
    val northingM: Double?,
    val heightM: Double?,
    val unit: LengthUnit,
    val outsideZone: Boolean,
    @Deprecated("Legacy-engine intermediate: its height can be the intermediate ellipsoidal height and its unit the " +
        "requested one. Read the final values on PipelineCoordinate (heightM, zoneLabel, verticalDatumName, heightDetail).")
    val legacy: ConvertedCoordinate,
    val beta: BetaCoordinate?,
    val heightUnavailableReason: HeightUnavailableReason?,
    val modelHeight: ModelHeight?,
    val zoneLabel: String? = null,
    val verticalDatumName: String? = null,
    val heightDetail: HeightDetail? = null,
) {
    public val easting: Double? get() = eastingM?.let(unit::fromMetres)
    public val northing: Double? get() = northingM?.let(unit::fromMetres)
    public val height: Double? get() = heightM?.let(unit::fromMetres)
}

/**
 * Unified JVM conversion entry point. The caller supplies data models and registries; no model is
 * substituted when unavailable. The default beta registry contains no beta transformations.
 *
 * @param geoid18 GEOID18 undulation lookup for [VerticalReference.GEOID18_ORTHOMETRIC].
 * @param frames verified transformations for legacy output and EGM heights.
 * @param betaFrames registry for NSRS 2022 beta output and GEOID2022 heights; must explicitly contain the
 *   beta edges (e.g. [FrameTransformationRegistry.NSRS2022_BETA]) for those to be available.
 * @param globalModel EGM96 / EGM2008 models by id; null = not available (never substituted).
 * @param geoid2022 the one GEOID2022 input: the time-dependent model, resolved only when a GEOID2022 height
 *   is requested for a position with an ellipsoidal height; null = not available
 *   ([ModelHeight.MissingModel]). Its [TimeDependentGeoid.info] is kept in [ModelHeight] results. A raw
 *   `(lat, lon, epoch) -> GeoidResult` lookup can be wrapped with [TimeDependentGeoid.of].
 */
public class ConversionPipeline(
    geoid18: GeoidLookup,
    frames: FrameTransformationRegistry = FrameTransformationRegistry.DEFAULT,
    betaFrames: FrameTransformationRegistry = FrameTransformationRegistry.DEFAULT,
    private val globalModel: (GeoidModelId) -> GeoidModel? = { null },
    private val geoid2022: () -> TimeDependentGeoid? = { null },
) {
    private val legacy: CoordinateConverter = CoordinateConverter(geoid18, frames)
    private val globalHeights: ModelHeightConverter = ModelHeightConverter(frames)
    private val betaHeights: ModelHeightConverter = ModelHeightConverter(betaFrames)
    private val betaCoordinates: BetaCoordinateConverter = BetaCoordinateConverter(betaFrames)

    /** Convert a position without applying any application fallback or presentation policy. */
    public fun convert(source: SourcePosition, request: ConversionRequest): PipelineCoordinate {
        if (request.horizontal is HorizontalOutput.Beta || request.height == HeightOutput.Geoid2022) {
            require(request.allowBeta) { "Beta products require explicit opt-in" }
        }
        val horizontal = request.horizontal
        val legacyHorizontal = horizontal as? HorizontalOutput.Legacy
        val legacyHeight = (request.height as? HeightOutput.Legacy)?.reference ?: VerticalReference.ELLIPSOIDAL
        val base = legacy.convert(source, OutputSystem(
            horizontal = legacyHorizontal?.system ?: TargetSystem.Geographic,
            datum = legacyHorizontal?.datum ?: GeodeticDatum.WGS84_ITRF2014,
            unit = request.unit,
            vertical = legacyHeight,
        ))
        val beta = (horizontal as? HorizontalOutput.Beta)?.let {
            betaCoordinates.convert(source, it.target, request.allowBeta)
        }
        val modelHeight = when (val choice = request.height) {
            is HeightOutput.Legacy -> null
            is HeightOutput.Global -> globalHeights.global(source, choice.model, globalModel)
            HeightOutput.Geoid2022 -> betaHeights.geoid2022Model(source, request.allowBeta, geoid2022)
        }
        val height = when {
            modelHeight != null -> (modelHeight as? ModelHeight.Value)?.heightM
            beta != null && legacyHeight == VerticalReference.ELLIPSOIDAL -> beta.ellipsoidalHeightM
            else -> base.heightM
        }
        val unit = if (horizontal is HorizontalOutput.Beta && horizontal.target is BetaTarget.StatePlane &&
            request.unit == LengthUnit.US_SURVEY_FOOT) LengthUnit.INTERNATIONAL_FOOT else request.unit
        @Suppress("DEPRECATION")
        return PipelineCoordinate(
            frame = beta?.frame ?: base.datum.frame,
            epochYear = source.epochYear,
            latDeg = beta?.latDeg ?: base.latDeg,
            lonDeg = beta?.lonDeg ?: base.lonDeg,
            eastingM = if (beta != null) beta.eastingM else base.eastingM,
            northingM = if (beta != null) beta.northingM else base.northingM,
            heightM = height,
            unit = unit,
            outsideZone = beta?.outsideZone ?: base.outsideZone,
            legacy = base,
            beta = beta,
            heightUnavailableReason = if (modelHeight == null) base.heightUnavailableReason else null,
            modelHeight = modelHeight,
            zoneLabel = base.zoneLabel,
            verticalDatumName = base.verticalDatumName,
            heightDetail = heightDetail(source, request, legacyHeight, base, beta, modelHeight, height),
        )
    }

    private fun heightDetail(
        source: SourcePosition, request: ConversionRequest, legacyHeight: VerticalReference,
        base: ConvertedCoordinate, beta: BetaCoordinate?, modelHeight: ModelHeight?, finalHeightM: Double?,
    ): HeightDetail? = when (val choice = request.height) {
        is HeightOutput.Global, HeightOutput.Geoid2022 -> {
            val frame = if (choice == HeightOutput.Geoid2022) ReferenceFrame.ITRF2020 else GeodeticDatum.WGS84_ITRF2014.frame
            val model = if (choice is HeightOutput.Global) choice.model else GeoidModelId.GEOID2022
            when (modelHeight) {
                is ModelHeight.Value -> HeightDetail(modelHeight.ellipsoidalHeightM, frame, modelHeight.undulationM, model)
                is ModelHeight.GeoidUnavailable -> HeightDetail(modelHeight.ellipsoidalHeightM, frame, null, model)
                else -> HeightDetail(null, null, null, model)
            }
        }
        is HeightOutput.Legacy -> when (legacyHeight) {
            VerticalReference.ELLIPSOIDAL -> HeightDetail(finalHeightM, if (finalHeightM == null) null else (beta?.frame ?: base.datum.frame), null, null)
            VerticalReference.GEOID18_ORTHOMETRIC -> HeightDetail(base.geoid18EllipsoidalHeightM,
                if (base.geoid18EllipsoidalHeightM == null) null else GeodeticDatum.NAD83_2011.frame, base.geoid18UndulationM, GeoidModelId.GEOID18)
            VerticalReference.RECEIVER_MSL -> HeightDetail(source.ellipsoidalHeightM,
                if (source.ellipsoidalHeightM == null) null else source.datum.frame, null, null)
        }
    }
}
