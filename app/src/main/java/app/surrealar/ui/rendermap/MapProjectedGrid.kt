package app.surrealar.ui.rendermap

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.datum.*
import io.github.pennstatecs.geokit.grid.*

/** Map frame adapter, not a second projection engine. Zero ellipsoidal height is an explicit
 * visualization approximation, at the requested reference epoch; no terrain or ground grid. */
internal object MapProjectedGrid {
    data class Drawing(val result:GridResult,val note:String)
    fun generate(request:GridRequest,s:CoordinateSystemSettings,epoch:CoordinateEpoch):Drawing {
        if(s.effectiveHorizontal!=HorizontalSystem.STATE_PLANE && s.effectiveHorizontal!=HorizontalSystem.SPCS2022)
            return Drawing(ProjectedGrid.generate(request),"WGS84 UTM overlay")
        val beta=s.effectiveHorizontal==HorizontalSystem.SPCS2022
        val registry=if(beta)CrsRegistry(FrameTransformationRegistry.NSRS2022_BETA) else CrsRegistry.DEFAULT
        val frames=registry.frameRegistry
        val lookup=if(beta)registry.byId(s.spcs2022Zone.orEmpty()) else registry.byEpsg(s.spcsZoneEpsg)
        fun refusal(detail:String)=Drawing(GridResult.Unsupported(GridUnsupportedReason.UNSUPPORTED_CRS,detail),"")
        val definition=(lookup as? CrsLookup.Found)?.definition ?: return refusal("Configured zone unavailable")
        if(definition.catalog!=(if(beta)CrsCatalogId.SPCS2022 else CrsCatalogId.SPCS83))return refusal("Wrong zone catalog")
        val result=FrameAwareProjectedGrid.generate(request,definition,ReferenceFrame.WGS84_AS_ITRF2014,epoch,0.0,frames)
        return Drawing(result,if(result is GridResult.Grid) (if(beta)"beta · " else "")+
            "approx. h=0 · epoch "+String.format(java.util.Locale.US,"%.3f",epoch.decimalYear) else "")
    }
}
