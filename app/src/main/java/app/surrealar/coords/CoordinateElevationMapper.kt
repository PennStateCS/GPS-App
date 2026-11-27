package app.surrealar.coords

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.CoordinateConverter
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.LengthUnit
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.ModelHeightConverter
import io.github.pennstatecs.geokit.convert.OutputSystem
import io.github.pennstatecs.geokit.convert.TargetSystem
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid18Model
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import java.util.Locale
import io.github.pennstatecs.geokit.convert.SourcePosition as GeoSourcePosition

/** Maps GeoKit height components to the app's display-only elevation details. */
internal class CoordinateElevationMapper(
    private val engine: CoordinateConverter,
    private val globalHeights: ModelHeightConverter,
    private val betaHeights: ModelHeightConverter,
    private val globalGeoid: (GeoidModelId) -> GeoidModel?,
    private val geoid2022: () -> TimeDependentGeoid?,
) {
    fun map(src: GeoSourcePosition, settings: CoordinateSystemSettings, p: ConvertedPosition): ElevationDetail {
        val s = settings.forConversion()
        val unit = p.unit
        fun u(m: Double?) = m?.let { unit.fromMeters(it) }
        val geoSrc = src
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
                val hM = src.ellipsoidalHeightM?.let { engine.convert(geoSrc, NAD83_ELLIPSOIDAL).heightM }
                val bigH = p.height?.let { it * unit.metersPerUnit }
                common.copy(
                    ellipsoidalHeight = u(hM), ellipsoidalFrame = info.horizontalFrame,
                    undulation = if (hM != null && bigH != null) u(hM - bigH) else null,
                    geoidModel = info.label, geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.EGM2008, VerticalReference.EGM96 -> {
                val id = checkNotNull(s.vertical.globalGeoidModel())
                val g = if (geoSrc.ellipsoidalHeightM == null) null else globalHeights.global(geoSrc, id, globalGeoid)
                val info = if (id == GeoidModelId.EGM2008) GlobalGeoidModels.EGM2008_INFO else GlobalGeoidModels.EGM96_INFO
                common.copy(
                    ellipsoidalHeight = u(g.ellipsoidalHeight()), ellipsoidalFrame = ReferenceFrame.WGS84_AS_ITRF2014.displayName,
                    undulation = u((g as? ModelHeight.Value)?.undulationM), geoidModel = info.label,
                    geoidVersion = ElevationDetail.shortVersion(info),
                )
            }
            VerticalReference.GEOID2022 -> {
                val g = betaHeights.geoid2022Model(geoSrc, allowBeta = true, geoid2022)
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

    private companion object {
        val NAD83_ELLIPSOIDAL = OutputSystem(
            horizontal = TargetSystem.Geographic, datum = GeodeticDatum.NAD83_2011,
            unit = LengthUnit.METRE, vertical = io.github.pennstatecs.geokit.convert.VerticalReference.ELLIPSOIDAL,
        )
    }
}
