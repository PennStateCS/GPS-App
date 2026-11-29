package io.github.pennstatecs.geokit.gnss.nmea

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

/** Text-only NMEA 0183 sentence generation. Returned lines omit CR/LF; append CRLF for wire transport.
 * GGA height is MSL, never ellipsoidal. RMC uses UTC and a two-digit year (1969 through 2068).
 */
public object NmeaWriter {
    public fun frame(body:String):String {
        require(body.isNotEmpty() && body.substringBefore(',').isNotEmpty() &&
            body.all{it in ' '..'~' && it!='*' && it!='$'})
        var sum=0
        for(c in body)sum=sum xor c.code
        return "$"+body+"*"+sum.toString(16).uppercase(Locale.ROOT).padStart(2,'0')
    }

    /** GGA quality 0 explicitly has no position; other qualities require both coordinates.
     * Optional fields stay blank; no estimated values are invented.
     */
    public fun gga(time:Instant,latitudeDeg:Double?,longitudeDeg:Double?,quality:Int,
        satellites:Int?,hdop:Double?,altitudeMslM:Double?,geoidSeparationM:Double?,
        correctionAgeS:Double?):String {
        require(quality in 0..8 && (satellites==null||satellites in 0..99))
        require(hdop==null||hdop.isFinite()&&hdop>0)
        require(correctionAgeS==null||correctionAgeS.isFinite()&&correctionAgeS>=0)
        require(quality!=0 || altitudeMslM==null && geoidSeparationM==null)
        val p=position(latitudeDeg,longitudeDeg,quality!=0)
        return frame(listOf("GNGGA",clock(time),p[0],p[1],p[2],p[3],quality.toString(),
            satellites?.toString()?.padStart(2,'0')?:"",number(hdop),number(altitudeMslM),
            if(altitudeMslM==null)"" else "M",number(geoidSeparationM),
            if(geoidSeparationM==null)"" else "M",number(correctionAgeS),"").joinToString(","))
    }

    /** RMC speed in metres/second, converted to knots. Course is true bearing in degrees. */
    public fun rmc(time:Instant,latitudeDeg:Double?,longitudeDeg:Double?,active:Boolean,
        speedMps:Double?,courseDeg:Double?):String {
        require(speedMps==null||speedMps.isFinite()&&speedMps>=0)
        require(courseDeg==null||courseDeg.isFinite()&&courseDeg>=0&&courseDeg<360)
        require(time.atOffset(ZoneOffset.UTC).year in 1969..2068)
        val p=position(latitudeDeg,longitudeDeg,active)
        return frame(listOf("GNRMC",clock(time),if(active)"A" else "V",p[0],p[1],p[2],p[3],
            number(speedMps?.div(1852.0/3600)),number(courseDeg),date.format(time),"","").joinToString(","))
    }

    private val utc=DateTimeFormatter.ofPattern("HHmmss.SSS",Locale.ROOT).withZone(ZoneOffset.UTC)
    private val date=DateTimeFormatter.ofPattern("ddMMyy",Locale.ROOT).withZone(ZoneOffset.UTC)
    private fun clock(t:Instant)=utc.format(t)
    private fun number(v:Double?):String {
        if(v==null)return ""
        require(v.isFinite())
        return java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
    }
    private fun position(lat:Double?,lon:Double?,active:Boolean):List<String> {
        if(!active){require(lat==null&&lon==null);return listOf("","","","")}
        require(lat!=null&&lon!=null&&lat in -90.0..90.0&&lon in -180.0..180.0)
        fun coordinate(v:Double,width:Int):String {
            // Round total minutes before splitting to avoid emitting 60.000000 minutes.
            val total=round(abs(v)*60*1e7).toLong()
            val deg=total/600000000L
            val minutes=total%600000000L
            return deg.toString().padStart(width,'0')+(minutes/10000000).toString().padStart(2,'0')+"."+(minutes%10000000).toString().padStart(7,'0')
        }
        return listOf(coordinate(lat,2),if(lat<0)"S" else "N",coordinate(lon,3),if(lon<0)"W" else "E")
    }
}
