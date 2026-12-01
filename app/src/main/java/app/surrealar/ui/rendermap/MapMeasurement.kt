package app.surrealar.ui.rendermap

import io.github.pennstatecs.geokit.ellipsoid.Geodesic

/** Horizontal map measurement in the map's WGS84 plotting frame; not a grid or ground distance. */
internal object MapMeasurement {
    data class Position(val lat:Double,val lon:Double) {
        init { require(lat in -90.0..90.0 && lon in -180.0..180.0) }
    }
    data class Result(val distanceM:Double,val forwardAzimuth:Double?,val reverseAzimuth:Double?,
        val northM:Double,val eastM:Double)
    fun between(a:Position,b:Position):Result {
        val r=Geodesic.inverseMeasurement(a.lat,a.lon,b.lat,b.lon)
        return Result(r.distanceM,r.forwardAzimuth,r.reverseAzimuth,r.northM,r.eastM)
    }
}
