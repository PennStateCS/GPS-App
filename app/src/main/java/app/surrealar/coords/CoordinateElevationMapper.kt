package app.surrealar.coords

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.PipelineCoordinate
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid18Model
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import java.util.Locale
import io.github.pennstatecs.geokit.convert.SourcePosition as GeoSourcePosition

/**
 * Maps one GeoKit conversion result to the app's display-only elevation details. Every number (h, N, H) comes from
 * the same [PipelineCoordinate] as the displayed position ([PipelineCoordinate.heightDetail]: the NAD83(2011) h and
 * GEOID18 N actually used, or h and N of [ModelHeight] for EGM2008 / EGM96 / GEOID2022); nothing is converted again,
 * so a model becoming available between two calls cannot mix components. Only labels, units and formatting are
 * decided here. Null [result] (no pipeline result) gives the display-only parts.
 */
internal object CoordinateElevationMapper {
    fun map(src: GeoSourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition, result: PipelineCoordinate?): ElevationDetail {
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
                // The NAD83(2011) h and the GEOID18 N the height was computed from (not re-derived from the display).
                val d = result?.heightDetail
                common.copy(
                    ellipsoidalHeight = u(d?.ellipsoidalHeightM), ellipsoidalFrame = info.horizontalFrame,
                    undulation = if (p.height != null) u(d?.undulationM) else null,
                    geoidModel = info.label, geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.EGM2008, VerticalReference.EGM96 -> {
                val id = checkNotNull(s.vertical.globalGeoidModel())
                val g = if (src.ellipsoidalHeightM == null) null else result?.modelHeight
                val info = if (id == GeoidModelId.EGM2008) GlobalGeoidModels.EGM2008_INFO else GlobalGeoidModels.EGM96_INFO
                common.copy(
                    ellipsoidalHeight = u(g.ellipsoidalHeight()), ellipsoidalFrame = ReferenceFrame.WGS84_AS_ITRF2014.displayName,
                    undulation = u((g as? ModelHeight.Value)?.undulationM), geoidModel = info.label,
                    geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.GEOID2022 -> {
                // forConversion() keeps GEOID2022 only with the NSRS 2022 preview ON: the beta opt-in.
                val g = result?.modelHeight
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

    private fun ModelHeight?.ellipsoidalHeight(): Double? = when (this) {
        is ModelHeight.Value -> ellipsoidalHeightM
        is ModelHeight.GeoidUnavailable -> ellipsoidalHeightM
        else -> null
    }

}
