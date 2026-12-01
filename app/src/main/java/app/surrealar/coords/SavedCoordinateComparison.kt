package app.surrealar.coords

import app.surrealar.domain.model.Coordinate
import app.surrealar.settings.model.CoordinateSystemSettings
import io.github.pennstatecs.geokit.ellipsoid.Geodesic

/** Read-only comparison in the common plotting frame; no common-epoch propagation. */
internal object SavedCoordinateComparison {
    fun describe(a:Coordinate,b:Coordinate,s:CoordinateSystemSettings,service:CoordinateSystemService):String {
        require(a.id!=b.id)
        val known= listOf(a,b).all { StoredDatum.hasConsistentFrame(it.crsEpsg,it.sourceFrame) }
        if(!known)return "Comparison unavailable: a stored reference frame is unknown or inconsistent."
        val p=StoredDatum.plot(a);val q=StoredDatum.plot(b)
        val m=Geodesic.inverseMeasurement(p.latDeg,p.lonDeg,q.latDeg,q.lonDeg)
        val vertical=ElevationComparison.compare(service.coordinateDetails(a,s).second,service.coordinateDetails(b,s).second)
        fun angle(v:Double?)=v?.let{app.surrealar.util.AzimuthFormat.azimuthText(it)} ?: "Undefined"
        return buildString {
            append(a.name);append(" → ");append(b.name)
            append("\n\nEllipsoidal distance: ");append(service.lengthText(m.distanceM,3))
            append("\nForward true azimuth: ");append(angle(m.forwardAzimuth))
            append("\nReverse true azimuth: ");append(angle(m.reverseAzimuth))
            append("\nNorth component: ");append(service.deltaText(m.northM,3))
            append("\nEast component: ");append(service.deltaText(m.eastM,3))
            append("\nElevation B − A: ");append(vertical.deltaM?.let{service.deltaText(it,3)} ?: "Unavailable")
            append(" · ");append(vertical.reason)
            append("\n\nWGS84 plotting-frame geodesic, not grid or ground distance. Observation epochs are not propagated. This is a comparison of saved observations, not a survey accuracy certification.")
        }
    }
}
