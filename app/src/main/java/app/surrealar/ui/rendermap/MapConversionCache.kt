package app.surrealar.ui.rendermap

import app.surrealar.coords.*
import app.surrealar.domain.model.Coordinate
import app.surrealar.settings.model.CoordinateSystemSettings

/** View-scoped, main-thread cache. Complete immutable record + settings + data generation form
 * the key. Live fixes never enter this cache. Failed conversions are not cached. */
internal class MapConversionCache(private val service:CoordinateSystemService,private val capacity:Int=128) {
    private data class Key(val coordinate:Coordinate,val settings:CoordinateSystemSettings,val dataVersion:Long)
    private val entries=LinkedHashMap<Key,Pair<ConvertedPosition,ElevationDetail>>(16,0.75f,true)
    init {require(capacity>0)}
    fun details(c:Coordinate,s:CoordinateSystemSettings=service.settings):Pair<ConvertedPosition,ElevationDetail> {
        val key=Key(c,s,service.heightDataVersion.value)
        entries[key]?.let{return it}
        val result=service.coordinateDetails(c,s)
        entries[key]=result
        while(entries.size>capacity)entries.remove(entries.keys.first())
        return result
    }
    fun clear(){entries.clear()}
    fun retain(records:List<Coordinate>){
        val current=records.associateBy{it.id}
        entries.keys.removeAll {current[it.coordinate.id]!=it.coordinate}
    }
}
