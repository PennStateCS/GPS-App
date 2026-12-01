package app.surrealar.ui.rendermap

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.datum.*
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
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
        val frame=definition.frame ?: return refusal("Zone frame unavailable")
        val wgs=ReferenceFrame.WGS84_AS_ITRF2014
        val forward=frames.find(wgs,frame,epoch) as? FrameTransformationLookup.Available ?: return refusal("Forward frame unavailable")
        val reverse=frames.find(frame,wgs,epoch) as? FrameTransformationLookup.Available ?: return refusal("Inverse frame unavailable")
        val v=request.viewport
        if(v.westDeg>=v.eastDeg || v.southDeg>=v.northDeg ||
            v.southDeg !in -90.0..90.0 || v.northDeg !in -90.0..90.0 ||
            v.westDeg !in -180.0..180.0 || v.eastDeg !in -180.0..180.0)
            return refusal("Invalid or antimeridian viewport")
        val samples=buildList {
            for(i in 0..16) {
                val t=i/16.0
                val lat=v.southDeg+(v.northDeg-v.southDeg)*t
                val lon=v.westDeg+(v.eastDeg-v.westDeg)*t
                add(forward.apply(GeodeticPosition(lat,v.westDeg,0.0)))
                add(forward.apply(GeodeticPosition(lat,v.eastDeg,0.0)))
                add(forward.apply(GeodeticPosition(v.southDeg,lon,0.0)))
                add(forward.apply(GeodeticPosition(v.northDeg,lon,0.0)))
            }
        }
        if(samples.any { it.latDeg !in -90.0..90.0 || it.lonDeg !in -180.0..180.0 })return refusal("Frame conversion failed")
        val box=GeoViewport(samples.minOf{it.latDeg},samples.minOf{it.lonDeg},samples.maxOf{it.latDeg},samples.maxOf{it.lonDeg})
        if(box.eastDeg-box.westDeg>180.0)return refusal("Transformed viewport crosses antimeridian")
        val result=ProjectedGrid.generate(request.copy(viewport=box,crs=GridCrs.Projected(definition)))
        if(result !is GridResult.Grid)return Drawing(result,"")
        fun lines(input:List<GridLine>)=input.map { line -> line.copy(vertices=line.vertices.map {
            val point=reverse.apply(GeodeticPosition(it.latDeg,it.lonDeg,0.0))
            require(point.latDeg in -90.0..90.0 && point.lonDeg in -180.0..180.0)
            GridVertex(point.latDeg,point.lonDeg)
        }) }
        return Drawing(result.copy(eastingLines=lines(result.eastingLines),northingLines=lines(result.northingLines)),
            (if(beta)"beta · " else "")+"approx. h=0 · epoch "+String.format(java.util.Locale.US,"%.3f",epoch.decimalYear))
    }
}
