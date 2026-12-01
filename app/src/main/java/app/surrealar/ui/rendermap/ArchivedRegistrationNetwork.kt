package app.surrealar.ui.rendermap

import app.surrealar.coords.StoredDatum
import io.github.pennstatecs.geokit.local.LocalEnu
import org.json.JSONObject
import kotlin.math.hypot
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.HorizontalControlCoverage

/** Read-only projection of the archived solution, not the current model. Residuals are target
 * minus transformed source in the archive's anchor ENU frame. No solution is recomputed here. */
internal object ArchivedRegistrationNetwork {
    data class Position(val lat:Double,val lon:Double)
    data class Control(val id:String,val name:String,val role:String,val target:Position,
        val predicted:Position?,val residualM:Double?,val upM:Double?)
    data class Network(val anchor:Position,val controls:List<Control>,val solution:String,
        val fitRmsM:Double?,val checkRmsM:Double?,val hull:List<Position>,val outsideChecks:Set<String>?)
    private fun JSONObject.finite(key:String)=getDouble(key).also {require(it.isFinite())}
    private fun JSONObject.epoch()=optDouble("epoch").takeIf {it.isFinite()}
    private fun JSONObject.epsg()=if(isNull("crs"))null else getInt("crs")
    private fun plot(anchor:JSONObject,lat:Double,lon:Double,h:Double):Position {
        require(lat in -90.0..90.0 && lon in -180.0..180.0 && h.isFinite())
        val p=StoredDatum.plottedPosition(anchor.epsg(),lat,lon,h,anchor.epoch(),anchor.getLong("timestamp"))
        require(p.latDeg in -90.0..90.0 && p.lonDeg in -180.0..180.0)
        return Position(p.latDeg,p.lonDeg)
    }
    fun decode(record:JSONObject):Network {
        require(record.getInt("version")==1)
        val anchor=record.getJSONObject("anchor")
        require(StoredDatum.hasConsistentFrame(anchor.epsg(),anchor.optString("frame")))
        val lat=anchor.finite("latitude");val lon=anchor.finite("longitude");val h=anchor.finite("ellipsoidalHeightM")
        val origin=LocalEnu(lat,lon,h)
        val anchorPlot=plot(anchor,lat,lon,h)
        val name=record.getString("selectedSolution")
        val solution=when(name){
            "Translation only"->record.getJSONObject("translation")
            "Translation + heading"->record.getJSONObject("heading")
            "Robust heading"->record.getJSONObject("quality").getJSONObject("robust").getJSONObject("solution")
            "Vertical only"->record.getJSONObject("vertical")
            else->error("Unknown registration solution")
        }
        val pairs=record.getJSONArray("pairs");require(pairs.length() in 1..512)
        val residuals=mutableMapOf<Pair<String,String>,DoubleArray>()
        fun report(role:String,key:String):Double? {
            val r=solution.optJSONObject(key) ?: return null
            val points=r.getJSONArray("points");require(points.length()<=512)
            for(i in 0 until points.length()){
                val p=points.getJSONObject(i);val e=p.getJSONArray("enu");require(e.length()==3)
                val v=DoubleArray(3){e.getDouble(it)};require(v.all{it.isFinite()})
                require(residuals.put(role to p.getString("id"),v)==null)
            }
            return r.finite("horizontalRmsM").also {require(it>=0)}
        }
        val fit=report("FIT","fit");val check=report("CHECK","check")
        val seen=HashSet<String>()
        val fitPoints=mutableListOf<CalibrationPoint>()
        val checks=mutableListOf<Pair<String,CalibrationPoint>>()
        val controls=(0 until pairs.length()).map { i->
            val pair=pairs.getJSONObject(i);val reference=pair.getJSONObject("reference")
            val id=reference.getString("id");require(seen.add(id))
            val role=pair.getString("role");require(role=="FIT" || role=="CHECK")
            require(reference.epsg()==anchor.epsg() && reference.optString("frame")==anchor.optString("frame"))
            val t=pair.getJSONArray("targetEnu");require(t.length()==3)
            val target=DoubleArray(3){t.getDouble(it)};require(target.all{it.isFinite()})
            fun position(e:Double,n:Double,u:Double):Position {
                val p=origin.toGeodetic(e,n,u);return plot(anchor,p.latDeg,p.lonDeg,p.heightM)
            }
            val point=CalibrationPoint(target[0],target[1],target[2])
            if(role=="FIT")fitPoints.add(point) else checks.add(id to point)
            val r=residuals.remove(role to id)
            Control(id,pair.optString("name","Control").take(100),role,
                position(target[0],target[1],target[2]),
                r?.let{position(target[0]-it[0],target[1]-it[1],target[2]-it[2])},
                r?.let{hypot(hypot(it[0],it[1]),it[2])},r?.get(2))
        }
        require(residuals.isEmpty())
        val coverage=HorizontalControlCoverage.coverage(fitPoints,checks.map{it.second})
        val hull=coverage?.first?.map { val v=origin.toGeodetic(it.eastM,it.northM,it.upM);plot(anchor,v.latDeg,v.lonDeg,v.heightM) }.orEmpty()
        val outside=coverage?.second?.let { flags->checks.filterIndexed { i,_->flags[i] }.map{it.first}.toSet() }
        return Network(anchorPlot,controls,name,fit,check,hull,outside)
    }
}
