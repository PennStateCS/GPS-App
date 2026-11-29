package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.TimeDependentGeoid

/** Result of a model-based orthometric-height calculation. All lengths are metres. */
public sealed interface ModelHeight {
    /** The requested model and transformed ellipsoidal height used for the calculation.
     * [info] is null for a raw lookup without model metadata. */
    public data class Value(
        val heightM: Double,
        val ellipsoidalHeightM: Double,
        val undulationM: Double,
        val model: GeoidModelId,
        val verticalDatum: String,
        val info: GeoidModelInfo? = null,
    ) : ModelHeight

    /** No ellipsoidal height was supplied; the model is not accessed. */
    public data object MissingEllipsoidalHeight : ModelHeight

    /** The requested model was not supplied. */
    public data object MissingModel : ModelHeight

    /** The requested model did not provide an undulation. [info] is null for a raw lookup. */
    public data class GeoidUnavailable(
        val result: GeoidResult.Unavailable,
        val ellipsoidalHeightM: Double,
        val info: GeoidModelInfo? = null,
    ) : ModelHeight

    /** No verified frame transformation was available. */
    public data class FrameUnavailable(val result: FrameTransformationLookup.Unavailable) : ModelHeight
}

/**
 * Computes model-based heights without choosing data sources, fallback models, or display text.
 * [frames] must explicitly include beta transformations when those are required.
 */
internal class ModelHeightConverter(private val frames: FrameTransformationRegistry = FrameTransformationRegistry.DEFAULT) {
    private val converter: CoordinateConverter = CoordinateConverter(GeoidLookup.NONE, frames)

    /**
     * EGM96 or EGM2008: transform the source to WGS84 (ITRF2014), then calculate h - N.
     * The provider is invoked only when an ellipsoidal height exists.
     */
    public fun global(
        source: SourcePosition,
        id: GeoidModelId,
        model: (GeoidModelId) -> GeoidModel?,
    ): ModelHeight {
        require(id == GeoidModelId.EGM96 || id == GeoidModelId.EGM2008) { "Not a global EGM model: $id" }
        if (source.ellipsoidalHeightM == null) return ModelHeight.MissingEllipsoidalHeight
        val geoid = model(id) ?: return ModelHeight.MissingModel
        check(geoid.info.id == id) { "asked ${id.token}, got ${geoid.info.id.token}" }
        val position = converter.convert(source, WGS84_ELLIPSOIDAL)
        val h = checkNotNull(position.heightM)
        return result(id, h, geoid.undulation(position.latDeg, position.lonDeg), geoid.info)
    }

    /**
     * GEOID2022 beta: transform to ITRF2020 at the source epoch and calculate h - N(epoch).
     * Callers must explicitly enable beta products. The lookup is not resolved for missing heights.
     */
    public fun geoid2022(
        source: SourcePosition,
        allowBeta: Boolean,
        lookup: () -> ((Double, Double, Double) -> GeoidResult)?,
    ): ModelHeight {
        require(allowBeta) { "GEOID2022 requires explicit beta opt-in" }
        val h = source.ellipsoidalHeightM ?: return ModelHeight.MissingEllipsoidalHeight
        val model = lookup() ?: return ModelHeight.MissingModel
        val transform = when (val t = frames.find(source.datum.frame, ReferenceFrame.ITRF2020, CoordinateEpoch(source.epochYear))) {
            is FrameTransformationLookup.Available -> t
            is FrameTransformationLookup.Unavailable -> return ModelHeight.FrameUnavailable(t)
        }
        val p = transform.apply(GeodeticPosition(source.latDeg, source.lonDeg, h))
        return result(GeoidModelId.GEOID2022, p.heightM, model(p.latDeg, p.lonDeg, source.epochYear))
    }

    /** Like [geoid2022], retaining the supplied model's dataset metadata in the result. */
    public fun geoid2022Model(
        source: SourcePosition,
        allowBeta: Boolean,
        model: () -> TimeDependentGeoid?,
    ): ModelHeight {
        var info: GeoidModelInfo? = null
        val result = geoid2022(source, allowBeta) {
            model()?.let {
                info = it.info
                check(it.info.id == GeoidModelId.GEOID2022) { "asked GEOID2022, got ${it.info.id.token}" }
                it::undulationAt
            }
        }
        return when (result) {
            is ModelHeight.Value -> result.copy(info = info)
            is ModelHeight.GeoidUnavailable -> result.copy(info = info)
            else -> result
        }
    }

    private fun result(id: GeoidModelId, h: Double, n: GeoidResult, info: GeoidModelInfo? = null): ModelHeight {
        check(n.model == id) { "asked ${id.token}, got ${n.model.token}" }
        return when (n) {
            is GeoidResult.Value -> ModelHeight.Value(n.orthometricHeightM(h), h, n.undulationM, id, n.verticalDatum, info)
            is GeoidResult.Unavailable -> ModelHeight.GeoidUnavailable(n, h, info)
        }
    }

    private companion object {
        val WGS84_ELLIPSOIDAL: OutputSystem = OutputSystem(
            horizontal = TargetSystem.Geographic, datum = GeodeticDatum.WGS84_ITRF2014,
            unit = LengthUnit.METRE, vertical = VerticalReference.ELLIPSOIDAL,
        )
    }
}
