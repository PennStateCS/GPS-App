package io.github.pennstatecs.geokit.grid

import io.github.pennstatecs.geokit.crs.CrsDefinition
import io.github.pennstatecs.geokit.datum.*
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition

/** Frame-aware visualization grid. Bounds and line values are in the projected CRS; returned
 * vertices are in the plotting frame, at an explicitly assumed ellipsoidal height and epoch.
 * This is not a terrain/ground grid or an epoch propagation model. */
public object FrameAwareProjectedGrid {
    public fun generate(request:GridRequest,definition:CrsDefinition,plottingFrame:ReferenceFrame,
        epoch:CoordinateEpoch,assumedHeightM:Double,frames:FrameTransformationRegistry):GridResult {
        fun refusal(detail:String)=GridResult.Unsupported(GridUnsupportedReason.UNSUPPORTED_CRS,detail,definition)
        if(!assumedHeightM.isFinite())return refusal("Assumed height must be finite")
        return try { generateChecked(request,definition,plottingFrame,epoch,assumedHeightM,frames) }
        catch(e:IllegalArgumentException){refusal(e.message ?: "Invalid transformed geometry")}
    }
    private fun generateChecked(request:GridRequest,definition:CrsDefinition,plottingFrame:ReferenceFrame,
        epoch:CoordinateEpoch,assumedHeightM:Double,frames:FrameTransformationRegistry):GridResult {
        fun refusal(detail:String)=GridResult.Unsupported(GridUnsupportedReason.UNSUPPORTED_CRS,detail,definition)
        val frame=definition.frame ?: return refusal("Zone frame unavailable")
        val wgs=plottingFrame
        val forward=frames.find(wgs,frame,epoch) as? FrameTransformationLookup.Available ?: return refusal("Forward frame unavailable")
        val reverse=frames.find(frame,wgs,epoch) as? FrameTransformationLookup.Available ?: return refusal("Inverse frame unavailable")
        val v=request.viewport
        if(v.westDeg>=v.eastDeg || v.southDeg>=v.northDeg ||
            v.southDeg !in -90.0..90.0 || v.northDeg !in -90.0..90.0 ||
            v.westDeg !in -180.0..180.0 || v.eastDeg !in -180.0..180.0)
            return refusal("Invalid or antimeridian viewport")
        val samples=buildList {
            for(i in 0 until request.edgeSamplesPerSide) {
                val t=i.toDouble()/(request.edgeSamplesPerSide-1)
                val lat=v.southDeg+(v.northDeg-v.southDeg)*t
                val lon=v.westDeg+(v.eastDeg-v.westDeg)*t
                add(forward.apply(GeodeticPosition(lat,v.westDeg,assumedHeightM)))
                add(forward.apply(GeodeticPosition(lat,v.eastDeg,assumedHeightM)))
                add(forward.apply(GeodeticPosition(v.southDeg,lon,assumedHeightM)))
                add(forward.apply(GeodeticPosition(v.northDeg,lon,assumedHeightM)))
            }
        }
        if(samples.any { it.latDeg !in -90.0..90.0 || it.lonDeg !in -180.0..180.0 })return refusal("Frame conversion failed")
        val box=GeoViewport(samples.minOf{it.latDeg},samples.minOf{it.lonDeg},samples.maxOf{it.latDeg},samples.maxOf{it.lonDeg})
        if(box.eastDeg-box.westDeg>180.0)return refusal("Transformed viewport crosses antimeridian")
        val result=ProjectedGrid.generate(request.copy(viewport=box,crs=GridCrs.Projected(definition)))
        if(result !is GridResult.Grid)return result
        fun lines(input:List<GridLine>)=input.map { line -> line.copy(vertices=line.vertices.map {
            val point=reverse.apply(GeodeticPosition(it.latDeg,it.lonDeg,assumedHeightM))
            require(point.latDeg in -90.0..90.0 && point.lonDeg in -180.0..180.0)
            GridVertex(point.latDeg,point.lonDeg)
        }) }

        return result.copy(eastingLines=lines(result.eastingLines),northingLines=lines(result.northingLines))
    }
}
