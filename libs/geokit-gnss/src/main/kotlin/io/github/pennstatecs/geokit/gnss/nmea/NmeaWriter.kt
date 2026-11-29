package io.github.pennstatecs.geokit.gnss.nmea

import io.github.pennstatecs.geokit.accuracy.HorizontalCovariance
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

/** Text-only NMEA 0183 sentence generation. Returned lines omit CR/LF; append CRLF for wire transport.
 * GGA height is MSL, never ellipsoidal. RMC uses UTC and a two-digit year (1969 through 2068, the registry's pivot).
 * Times are UTC with milliseconds (truncated, never rounded, so a time never rolls over a second or midnight).
 * Numeric fields use fixed decimals (HDOP 1, heights 3, correction age 1, speed and course 2, GST 4/2; half-up on the
 * shortest decimal representation of the double) instead of full double precision, and are locale-independent.
 * Coordinates keep 7 decimal minutes (~0.2 mm), like high-precision receivers, so a full GGA can exceed
 * the NMEA 0183 limit of 82 characters; consumers that enforce that limit need fewer coordinate decimals.
 * Positive values that a field's decimals would round to zero (HDOP, GST sigmas) are rejected, because the
 * registry reads a zero DOP or sigma as unavailable. Every line is at most [MAX_LINE_LENGTH] characters.
 */
public object NmeaWriter {
    /** Longest line (without CR/LF) produced by [frame]: TcpNmeaSource's bounded reader discards longer records. */
    public const val MAX_LINE_LENGTH: Int = 4096

    /** `$body*hh` with the XOR checksum of [body] (printable ASCII, no `$` or `*`, non-empty address). */
    @JvmStatic
    public fun frame(body:String):String {
        require(body.isNotEmpty() && body.substringBefore(',').isNotEmpty() &&
            body.all{it in ' '..'~' && it!='*' && it!='$'})
        require(body.length+4<=MAX_LINE_LENGTH){"NMEA line longer than $MAX_LINE_LENGTH characters"}
        var sum=0
        for(c in body)sum=sum xor c.code
        return "$"+body+"*"+sum.toString(16).uppercase(Locale.ROOT).padStart(2,'0')
    }

    /** GGA quality 0 explicitly has no position; other qualities require both coordinates.
     * Optional fields stay blank; no estimated values are invented. HDOP must be > 0 and ≥ 0.05 (one decimal).
     */
    @JvmStatic
    public fun gga(time:Instant,latitudeDeg:Double?,longitudeDeg:Double?,quality:Int,
        satellites:Int?,hdop:Double?,altitudeMslM:Double?,geoidSeparationM:Double?,
        correctionAgeS:Double?):String {
        require(quality in 0..8 && (satellites==null||satellites in 0..99))
        require(hdop==null||hdop.isFinite()&&hdop>0)
        require(correctionAgeS==null||correctionAgeS.isFinite()&&correctionAgeS>=0)
        require(quality!=0 || altitudeMslM==null && geoidSeparationM==null)
        val p=position(latitudeDeg,longitudeDeg,quality!=0)
        return frame(listOf("GNGGA",clock(time),p[0],p[1],p[2],p[3],quality.toString(),
            satellites?.toString()?.padStart(2,'0')?:"",positive(hdop,1,"HDOP"),number(altitudeMslM,3),
            if(altitudeMslM==null)"" else "M",number(geoidSeparationM,3),
            if(geoidSeparationM==null)"" else "M",number(correctionAgeS,1),"").joinToString(","))
    }

    /** RMC speed in metres/second, converted to knots. Course is true bearing in degrees [0, 360); a course that
     * rounds to 360.00 is written 0.00.
     */
    @JvmStatic
    public fun rmc(time:Instant,latitudeDeg:Double?,longitudeDeg:Double?,active:Boolean,
        speedMps:Double?,courseDeg:Double?):String {
        require(speedMps==null||speedMps.isFinite()&&speedMps>=0)
        require(courseDeg==null||courseDeg.isFinite()&&courseDeg>=0&&courseDeg<360)
        require(time.atOffset(ZoneOffset.UTC).year in 1969..2068)
        val p=position(latitudeDeg,longitudeDeg,active)
        return frame(listOf("GNRMC",clock(time),if(active)"A" else "V",p[0],p[1],p[2],p[3],
            number(speedMps?.div(1852.0/3600),2),number(courseDeg,2).let{if(it=="360.00")"0.00" else it},date.format(time),"","").joinToString(","))
    }

    /** GST reported one-sigma errors in metres; orientation of the semi-major axis clockwise from true north,
     * [0, 180]. Null denotes unavailable; positive values that round to zero are rejected rather
     * than silently becoming unavailable in a standard parser. No residual RMS inferred.
     * The values are the caller's *reported* accuracy and need not match any simulated noise: only major ≥ minor
     * is enforced, so deliberately inconsistent or misleading statistics can be written. See [gstFromCovariance].
     */
    @JvmStatic
    public fun gst(time:Instant,rmsM:Double?,majorM:Double?,minorM:Double?,orientationDeg:Double?,
        northSigmaM:Double?,eastSigmaM:Double?,upSigmaM:Double?):String {
        require(orientationDeg==null||orientationDeg.isFinite()&&orientationDeg in 0.0..180.0)
        require(majorM==null||minorM==null||majorM>=minorM)
        return frame(listOf("GNGST",clock(time),positive(rmsM,4,"GST value"),positive(majorM,4,"GST value"),
            positive(minorM,4,"GST value"),number(orientationDeg,2),positive(northSigmaM,4,"GST value"),
            positive(eastSigmaM,4,"GST value"),positive(upSigmaM,4,"GST value")).joinToString(","))
    }

    /** GST whose ellipse and north/east sigmas are consistent with a reported horizontal covariance (m²; must be
     * positive semidefinite): one-sigma ellipse, semi-axes the square roots of its eigenvalues, orientation of the
     * major axis clockwise from north (blank when the ellipse is circular). A zero-variance axis cannot be written
     * (GST reads 0 as unavailable) and is rejected. [upSigmaM] and [rmsM] are optional. Reported accuracy only:
     * nothing here is connected to simulated noise.
     */
    @JvmStatic
    public fun gstFromCovariance(time:Instant,rmsM:Double?,eastVarianceM2:Double,northVarianceM2:Double,
        eastNorthCovarianceM2:Double,upSigmaM:Double?):String {
        val covariance=HorizontalCovariance(eastVarianceM2,northVarianceM2,eastNorthCovarianceM2)
        // p = 1 − e^(−1/2) makes HorizontalCovariance's chi-square(2) scale √(−2 ln(1−p)) equal to 1 (one sigma).
        val e=covariance.confidenceEllipse(-Math.expm1(-0.5))
        return gst(time,rmsM,e.semiMajorM,e.semiMinorM,e.majorBearingDeg,sqrt(northVarianceM2),
            sqrt(eastVarianceM2),upSigmaM)
    }

    private val utc=DateTimeFormatter.ofPattern("HHmmss.SSS",Locale.ROOT).withZone(ZoneOffset.UTC)
    private val date=DateTimeFormatter.ofPattern("ddMMyy",Locale.ROOT).withZone(ZoneOffset.UTC)
    private fun clock(t:Instant)=utc.format(t)
    private fun number(v:Double?,decimals:Int):String {
        if(v==null)return ""
        require(v.isFinite())
        return java.math.BigDecimal.valueOf(v).setScale(decimals,java.math.RoundingMode.HALF_UP).toPlainString()
    }
    private fun positive(v:Double?,decimals:Int,name:String):String {
        if(v==null)return ""
        require(v.isFinite()&&v>0){"$name must be positive"}
        val s=number(v,decimals)
        require(s.toDouble()>0){"$name rounds to zero"}
        return s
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
