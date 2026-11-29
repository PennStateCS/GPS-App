package io.github.pennstatecs.geokit.gnss.ntrip

/** Selected fields of a SOURCETABLE STR record. Unknown optional coordinates remain null, including the common
 * `0.00;0.00` "not published" placeholder. Longitudes published as 0..360 east are normalised to -180..180.
 * No credentials, transport or connection to a caster is performed.
 */
public class NtripMountpoint internal constructor(
    public val mountpoint:String, public val identifier:String, public val format:String,
    public val formatDetails:String, public val carrier:String, public val navigationSystems:String,
    public val network:String, public val country:String, public val latitudeDeg:Double?,
    public val longitudeDeg:Double?, public val requiresNmea:Boolean?,
    public val authentication:String, public val bitrateBps:Int?
)

/** Parsed stream records and diagnostics. Caster/network records are counted but not interpreted. */
public class NtripSourceTable internal constructor(
    mountpoints:List<NtripMountpoint>,public val terminated:Boolean,
    public val malformedRecords:Int,public val otherRecords:Int
) {
    public val mountpoints:List<NtripMountpoint> = java.util.Collections.unmodifiableList(ArrayList(mountpoints))
}

/** Parses a decoded NTRIP source-table body, not HTTP/ICY headers or chunked transfer encoding.
 * Input must be bounded by the caller before allocation. Malformed STR records are counted
 * and skipped; unknown optional fields are not fabricated. Does not select a mountpoint.
 */
public object NtripSourceTableParser {
    public fun parse(body:String):NtripSourceTable {
        val streams=ArrayList<NtripMountpoint>()
        var terminated=false;var malformed=0;var other=0
        for(raw in body.lineSequence()){
            val line=raw.trimEnd('\r')
            if(line.isBlank())continue
            if(line.trim()=="ENDSOURCETABLE"){terminated=true;break}
            val f=line.split(';')
            if(f.firstOrNull()!="STR"){other++;continue}
            // 18 fields when the trailing misc field is omitted, 19 with it.
            if(f.size<18||f[1].isBlank()){malformed++;continue}
            fun coordinate(index:Int,min:Double,max:Double):Double? =
                f[index].trim().toDoubleOrNull()?.takeIf{it.isFinite()&&it in min..max}
            var lat=coordinate(9,-90.0,90.0)
            var lon=coordinate(10,-180.0,360.0)?.let{if(it>180.0)it-360.0 else it}
            if((f[9].isNotBlank()&&lat==null)||(f[10].isNotBlank()&&lon==null)){malformed++;continue}
            if(lat==0.0&&lon==0.0){lat=null;lon=null}
            val nmea=when(f[11]){"0"->false;"1"->true;else->null}
            val rate=f[17].toIntOrNull()?.takeIf{it>=0}
            streams.add(NtripMountpoint(f[1],f[2],f[3],f[4],f[5],f[6],f[7],f[8],lat,lon,nmea,f[15],rate))
        }
        return NtripSourceTable(streams,terminated,malformed,other)
    }
}
