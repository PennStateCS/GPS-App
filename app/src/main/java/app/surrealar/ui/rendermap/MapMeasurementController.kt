package app.surrealar.ui.rendermap

import android.content.Context
import app.surrealar.coords.CoordinateSystemService
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Two explicit map selections; no database writes and no use of live GNSS observations. */
internal class MapMeasurementController(
    private val map:()->GoogleMap?,
    private val context:()->Context?,
    private val service:CoordinateSystemService,
    private val notify:(String)->Unit,
    private val conversionCache:MapConversionCache?=null,
    private val activeChanged:(Boolean)->Unit,
) {
    private var first:LatLng?=null
    private var firstName=""
    private var firstRecord:app.surrealar.domain.model.Coordinate?=null
    private var line:Polyline?=null
    private val endpoints=mutableListOf<Marker>()
    private var dialog:androidx.appcompat.app.AlertDialog?=null
    var active=false
        private set

    fun toggle() {
        if(active){clear();return}
        clear()
        active=true;activeChanged(true)
        notify("Measure: select first saved point or map location")
    }
    fun accept(pos:LatLng,name:String,record:app.surrealar.domain.model.Coordinate?=null):Boolean {
        if(!active)return false
        if(pos.latitude !in -90.0..90.0 || pos.longitude !in -180.0..180.0)return true
        val a=first
        if(a==null) {
            first=pos;firstName=name;firstRecord=record
            map()?.addMarker(MarkerOptions().position(pos).title("Measure A"))?.let(endpoints::add)
            notify("Measure: select second point")
            return true
        }
        val result=MapMeasurement.between(MapMeasurement.Position(a.latitude,a.longitude),
            MapMeasurement.Position(pos.latitude,pos.longitude))
        map()?.addMarker(MarkerOptions().position(pos).title("Measure B"))?.let(endpoints::add)
        line=map()?.addPolyline(PolylineOptions().add(a,pos).geodesic(true).width(4f))
        active=false;activeChanged(false)
        val ctx=context() ?: return true
        val body=buildString {
            append(firstName.take(100)+" → "+name.take(100))
            append("\n\nEllipsoidal distance: "+service.lengthText(result.distanceM,3))
            append("\nTrue azimuth A → B: "+(result.forwardAzimuth?.let { app.surrealar.util.AzimuthFormat.azimuthText(it,3) } ?: "Undefined"))
            append("\nTrue azimuth B → A: "+(result.reverseAzimuth?.let { app.surrealar.util.AzimuthFormat.azimuthText(it,3) } ?: "Undefined"))
            append("\nLocal ΔN: "+service.deltaText(result.northM,3))
            append("\nLocal ΔE: "+service.deltaText(result.eastM,3))
            val start=firstRecord
            if(start!=null && record!=null) {
                val settings=service.settings
                val vertical=runCatching {
                    MapVerticalComparison.compare((conversionCache?.details(start,settings) ?: service.coordinateDetails(start,settings)).second,
                        (conversionCache?.details(record,settings) ?: service.coordinateDetails(record,settings)).second)
                }.getOrNull()
                append("\nHeight B − A: "+(vertical?.deltaM?.let { service.deltaText(it,3)+" · "+vertical.reason }
                    ?: (vertical?.reason ?: "Unavailable")))
                append("\nStored EPSG: "+(start.crsEpsg ?: "unknown")+" → "+(record.crsEpsg ?: "unknown"))
                append("\nStored epochs: "+(start.coordinateEpoch ?: "unknown")+" → "+(record.coordinateEpoch ?: "unknown"))
            } else append("\nHeight comparison unavailable for map taps")
            append("\n\nWGS84 map plotting positions. Epoch differences, target accuracy and datum assumptions are not verified. Map taps are approximate; not grid/ground distance or a survey accuracy certification.")
        }
        dialog=MaterialAlertDialogBuilder(ctx).setTitle("Point-to-point measurement").setMessage(body)
            .setPositiveButton("Done"){_,_->clear()}.setOnCancelListener { clear() }.show()
        return true
    }
    fun clear() {
        active=false;activeChanged(false)
        first=null;firstName="";firstRecord=null
        line?.remove();line=null
        endpoints.forEach { it.remove() };endpoints.clear()
        dialog?.dismiss();dialog=null
    }
}
