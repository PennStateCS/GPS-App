package app.surrealar.ui.rendermap

import app.surrealar.coords.StoredDatum
import io.github.pennstatecs.geokit.local.LocalEnu
import org.json.JSONObject
import io.github.pennstatecs.geokit.ar.calibration.RegistrationNetworkGeometry
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint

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
        val names=mutableMapOf<String,String>()
        val typed=(0 until pairs.length()).map { i->
            val pair=pairs.getJSONObject(i);val reference=pair.getJSONObject("reference")
            val id=reference.getString("id");require(seen.add(id))
            val role=pair.getString("role");require(role=="FIT" || role=="CHECK")
            require(reference.epsg()==anchor.epsg() && reference.optString("frame")==anchor.optString("frame"))
            val t=pair.getJSONArray("targetEnu");require(t.length()==3)
            val target=DoubleArray(3){t.getDouble(it)};require(target.all{it.isFinite()})
            val point=CalibrationPoint(target[0],target[1],target[2])
            val r=residuals.remove(role to id)
            names[id]=pair.optString("name","Control").take(100)
            RegistrationNetworkGeometry.Control(id,RegistrationNetworkGeometry.Role.valueOf(role),point,
                r?.let{CalibrationPoint(it[0],it[1],it[2])})
        }
        require(residuals.isEmpty())
        val geometry=RegistrationNetworkGeometry.build(origin,typed)
        val roles=typed.associate{it.id to it.role.name}
        fun position(p:io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition)=plot(anchor,p.latDeg,p.lonDeg,p.heightM)
        val controls=geometry.points.map { p->Control(p.id,names.getValue(p.id),roles.getValue(p.id),
            position(p.target),p.predicted?.let(::position),p.residualM,p.upM) }
        val hull=geometry.hull.map(::position)
        val outside=geometry.outsideChecks
        return Network(anchorPlot,controls,name,fit,check,hull,outside)
    }
}
