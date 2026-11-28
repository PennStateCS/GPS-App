package app.surrealar.coords

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.ConversionPipeline
import io.github.pennstatecs.geokit.convert.ConversionRequest
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.HeightOutput
import io.github.pennstatecs.geokit.convert.HorizontalOutput
import io.github.pennstatecs.geokit.convert.LengthUnit
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.TargetSystem
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid18Model
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import java.util.Locale
import io.github.pennstatecs.geokit.convert.SourcePosition as GeoSourcePosition
import io.github.pennstatecs.geokit.convert.VerticalReference as GeoVerticalReference

/**
 * Maps GeoKit height results to the app's display-only elevation details. Every number (h, N, H) comes
 * from the converter's own [ConversionPipeline]: the NAD83(2011) ellipsoidal height of a GEOID18 height,
 * and [ModelHeight] (h and N) for EGM2008 / EGM96 / GEOID2022. Only labels, units and formatting are
 * decided here.
 */
internal class CoordinateElevationMapper(private val pipeline: ConversionPipeline) {
    fun map(src: GeoSourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition): ElevationDetail {
        val s = settings.forConversion()
        val unit = p.unit
        fun u(m: Double?) = m?.let { unit.fromMeters(it) }
        val common = ElevationDetail(
            unit = unit, vertical = s.vertical, ellipsoidalHeight = null, ellipsoidalFrame = null,
            orthometricHeight = p.height, undulation = null, geoidModel = null, geoidVersion = null,
            verticalReference = p.verticalLabel, epochYear = p.epochYear, beta = s.vertical.isBeta,
            loading = p.heightLoading, unavailableReason = p.heightUnavailableReason,
        )
        return when (s.vertical) {
            VerticalReference.ELLIPSOIDAL -> common.copy(
                ellipsoidalHeight = p.height, ellipsoidalFrame = CoordinateFormat.datumLabel(p), orthometricHeight = null,
                verticalReference = ElevationDetail.ELLIPSOID,
            )
            VerticalReference.RECEIVER_MSL -> common.copy(
                ellipsoidalHeight = u(src.ellipsoidalHeightM), ellipsoidalFrame = src.datum.frame.displayName,
                geoidModel = ElevationDetail.RECEIVER_MODEL, verticalReference = ElevationDetail.RECEIVER_MODEL,
            )
            VerticalReference.NAVD88_GEOID18 -> {
                val info = Geoid18Model.INFO
                // The NAD83(2011) ellipsoidal height GEOID18 is subtracted from (the pipeline's legacy engine).
                val hM = src.ellipsoidalHeightM?.let { pipeline.convert(src, NAD83_ELLIPSOIDAL).heightM }
                // N as shown: h minus the displayed H (back in metres), so h − N = H on screen.
                val bigH = p.height?.let { it * unit.metersPerUnit }
                common.copy(
                    ellipsoidalHeight = u(hM), ellipsoidalFrame = info.horizontalFrame,
                    undulation = if (hM != null && bigH != null) u(hM - bigH) else null,
                    geoidModel = info.label, geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.EGM2008, VerticalReference.EGM96 -> {
                val id = checkNotNull(s.vertical.globalGeoidModel())
                val g = if (src.ellipsoidalHeightM == null) null else modelHeight(src, HeightOutput.Global(id), allowBeta = false)
                val info = if (id == GeoidModelId.EGM2008) GlobalGeoidModels.EGM2008_INFO else GlobalGeoidModels.EGM96_INFO
                common.copy(
                    ellipsoidalHeight = u(g.ellipsoidalHeight()), ellipsoidalFrame = ReferenceFrame.WGS84_AS_ITRF2014.displayName,
                    undulation = u((g as? ModelHeight.Value)?.undulationM), geoidModel = info.label,
                    geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.GEOID2022 -> {
                // forConversion() keeps GEOID2022 only with the NSRS 2022 preview ON: the beta opt-in.
                val g = modelHeight(src, HeightOutput.Geoid2022, allowBeta = true)
                val info = Geoid2022Model.INFO
                common.copy(
                    ellipsoidalHeight = u(g.ellipsoidalHeight()),
                    ellipsoidalFrame = String.format(Locale.US, "ITRF2020 epoch %.3f", src.epochYear),
                    undulation = u((g as? ModelHeight.Value)?.undulationM), geoidModel = info.label,
                    geoidVersion = ElevationDetail.shortVersion(info),
                    verticalReference = Geoid2022Model.VERTICAL_DATUM, epochYear = src.epochYear,
                )
            }
        }
    }

    /**
     * The pipeline's model height for [src]. The horizontal request is geographic in the source's own datum,
     * so the legacy part of the pipeline performs no datum step (nothing beyond the model height itself
     * can fail or be computed).
     */
    private fun modelHeight(src: GeoSourcePosition, height: HeightOutput, allowBeta: Boolean): ModelHeight =
        checkNotNull(pipeline.convert(src, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.Geographic, src.datum), height, LengthUnit.METRE, allowBeta,
        )).modelHeight)

    private fun ModelHeight?.ellipsoidalHeight(): Double? = when (this) {
        is ModelHeight.Value -> ellipsoidalHeightM
        is ModelHeight.GeoidUnavailable -> ellipsoidalHeightM
        else -> null
    }

    private companion object {
        val NAD83_ELLIPSOIDAL = ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011),
            HeightOutput.Legacy(GeoVerticalReference.ELLIPSOIDAL),
        )
    }
}
