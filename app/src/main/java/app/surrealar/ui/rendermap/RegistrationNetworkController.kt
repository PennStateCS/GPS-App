package app.surrealar.ui.rendermap

import android.content.Context
import app.surrealar.coords.CoordinateSystemService
import app.surrealar.ui.openinar.RegistrationHistory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.*
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.*

/** Explicit history selection, read-only archived controls, lifecycle-fenced IO. */
internal class RegistrationNetworkController(
    private val map:()->GoogleMap?,
    private val context:()->Context?,
    private val scope:()->CoroutineScope,
    private val selectedId:()->String?,
    private val service:CoordinateSystemService,
    private val notify:(String)->Unit
) {
    private var generation=0L
    private var job:Job?=null
    private var dialog:androidx.appcompat.app.AlertDialog?=null
    private val markers=mutableListOf<Marker>()
    private val lines=mutableListOf<Polyline>()
    private val details=mutableMapOf<Marker,String>()
    private var summary:String?=null
    fun toggle(){
        if(markers.isNotEmpty() || job?.isActive==true || dialog?.isShowing==true){clear();return}
        val id=selectedId() ?: run{notify("Select a model anchor first");return}
        val ctx=context() ?: return
        val owner=map() ?: return
        val token=++generation
        job=scope().launch {
            val entries=try{withContext(Dispatchers.IO){RegistrationHistory.list(ctx.applicationContext,id)}}
                catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
            if(token!=generation || map()!==owner || selectedId()!=id)return@launch
            if(entries.isEmpty()){notify("No registration history for selected anchor");return@launch}
            val labels=entries.map{java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.timestamp))+
                " · "+it.solution+" · "+it.status}.toTypedArray()
            dialog=MaterialAlertDialogBuilder(ctx).setTitle("Archived registration network")
                .setItems(labels){_,index->load(id,entries[index],owner,ctx,token)}
                .setNegativeButton("Cancel",null).show()
        }
    }
    private fun load(id:String,entry:RegistrationHistory.Entry,owner:GoogleMap,ctx:Context,token:Long){
        job=scope().launch {
            val result=try{withContext(Dispatchers.IO){
                val record=RegistrationHistory.load(ctx.applicationContext,id,entry.token)
                ArchivedRegistrationNetwork.decode(record) to RegistrationHistory.displayStatus(entry.token,record)
            }}catch(e:CancellationException){throw e}catch(_:Exception){null}
            if(token!=generation || map()!==owner || selectedId()!=id)return@launch
            if(result==null){notify("Archived network unavailable or incompatible");return@launch}
            val (network,status)=result
            try{
                fun pos(p:ArchivedRegistrationNetwork.Position)=LatLng(p.lat,p.lon)
                fun pin(p:LatLng,title:String,hue:Float,body:String){
                    owner.addMarker(MarkerOptions().position(p).title(title).zIndex(5f)
                        .icon(BitmapDescriptorFactory.defaultMarker(hue)))?.let{markers.add(it);details[it]=body}
                }
                pin(pos(network.anchor),"Archived anchor",BitmapDescriptorFactory.HUE_VIOLET,"Historical anchor; not current placement")
                for(c in network.controls){
                    val text="Archived "+c.role+" control · "+c.name+"\nSpatial residual: "+
                        (c.residualM?.let{service.lengthText(it,3)} ?: "Unavailable")+
                        "\nUp residual: "+(c.upM?.let{service.deltaText(it,3)} ?: "Unavailable")+
                        "\nHistorical solution: "+network.solution+" · "+status
                    pin(pos(c.target),c.role+" · "+c.name,
                        if(c.role=="FIT")BitmapDescriptorFactory.HUE_AZURE else BitmapDescriptorFactory.HUE_GREEN,text)
                    c.predicted?.let{predicted->
                        lines.add(owner.addPolyline(PolylineOptions().add(pos(predicted),pos(c.target))
                            .color(0xFFFF9800.toInt()).width(4f).zIndex(4f).geodesic(true)))
                    }
                }
                summary=network.solution+" · "+status+"\nFit controls: "+network.controls.count{it.role=="FIT"}+
                    " · Check controls: "+network.controls.count{it.role=="CHECK"}+
                    "\nHorizontal fit RMS: "+(network.fitRmsM?.let{service.lengthText(it,3)} ?: "Unavailable")+
                    "\nHorizontal check RMS: "+(network.checkRmsM?.let{service.lengthText(it,3)} ?: "Unavailable")+
                    "\nOrange lines: predicted → surveyed target, actual horizontal scale. Vertical residuals appear in marker details. Archived event, not proof of current placement or field accuracy."
                dialog=MaterialAlertDialogBuilder(ctx).setTitle("Historical registration").setMessage(summary)
                    .setPositiveButton("Show network",null).setNegativeButton("Clear"){_,_->clear()}.show()
            }catch(e:Exception){clear();notify("Unable to display archived network")}
        }
    }
    fun onMarker(marker:Marker):Boolean {
        val body=details[marker] ?: return false
        val ctx=context() ?: return true
        dialog?.dismiss()
        dialog=MaterialAlertDialogBuilder(ctx).setTitle(marker.title).setMessage(body).setPositiveButton("Close",null).show()
        return true
    }
    fun clear(){
        generation++;job?.cancel();job=null
        dialog?.dismiss();dialog=null
        markers.forEach{runCatching{it.remove()}};markers.clear();details.clear()
        lines.forEach{runCatching{it.remove()}};lines.clear();summary=null
    }
}
