package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.simulation.*
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcFields
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Synthetic ETC values in documented wire units. Accuracy coefficients are not
 * standard deviations in metres; no receiver performance is inferred.
 * The combination must decode as a well-formed ETC ([EtcFields.decode]): tilt off needs every field empty, setup,
 * alignment and fatal error need a notification and no values, compensating needs all six values (heading and tilt
 * direction in [0, 360], tilt in [0, 180], non-negative coefficients). Values are written as plain decimals in their
 * shortest exact form (never scientific notation; −0.0 is written 0.0), so they read back as the same doubles.
 */
public class SyntheticEtc(
    public val state:EtcStateCode,public val notification:EtcNotification,
    public val headingDeg:Double?,public val tiltDirectionDeg:Double?,public val tiltDeg:Double?,
    public val coefficientN:Double?,public val coefficientE:Double?,public val coefficientU:Double?
) {
    init {
        require(state!=EtcStateCode.UNRECOGNIZED&&notification!=EtcNotification.UNRECOGNIZED)
        require(EtcFields.decode(null,fields()).isWellFormed){"Invalid synthetic ETC fields"}
    }
    internal fun fields():List<String> = listOf(
        state.code?.toString().orEmpty(),notification.code?.toString()?.padStart(2,'0').orEmpty(),
        plain(headingDeg),plain(tiltDirectionDeg),plain(tiltDeg),plain(coefficientN),plain(coefficientE),plain(coefficientU))
    private fun plain(v:Double?):String {
        if(v==null)return ""
        require(v.isFinite()){"Non-finite ETC value"}
        return java.math.BigDecimal.valueOf(v).toPlainString()
    }
}

/** Offline documented GNETC sentence generation. ETC times have centisecond resolution, so [etc] requires a time on
 * a 10 ms boundary (it never truncates: a GGA at hhmmss.127 and an ETC at hhmmss.12 would be 7 ms apart and not
 * associated by EmlidTiltTracker's 5 ms tolerance). Write the matching GGA with the same instant.
 * A null time represents an empty time field.
 */
public object EmlidEtcWriter {
    private val utc=DateTimeFormatter.ofPattern("HHmmss.SS",Locale.ROOT).withZone(ZoneOffset.UTC)
    @JvmStatic
    public fun etc(time:Instant?,data:SyntheticEtc):String {
        require(time==null||time.nano%10_000_000==0){"ETC time must be a whole number of centiseconds"}
        return NmeaWriter.frame((listOf("GNETC",time?.let{utc.format(it)}.orEmpty())+data.fields()).joinToString(","))
    }
}

/** Synthetic pole geometry in a caller-defined local ENU frame. Direction is clockwise
 * from north, tilt from vertical, length from pole tip to antenna — the same conventions as geokit-core's
 * PoleUncertainty (tilt from vertical, azimuth clockwise from north): antenna − tip =
 * (L sin(tilt) sin(dir), L sin(tilt) cos(dir), L cos(tilt)). This is geometry,
 * not an emulation of proprietary firmware, phase-centre calibration or tilt accuracy. For geodetic output convert
 * [reportedEnuM] with geokit-core's LocalEnu.toGeodetic.
 */
public class SyntheticPole(public val lengthM:Double,public val tiltDeg:Double,public val directionDeg:Double) {
    init { require(lengthM.isFinite()&&lengthM>=0&&tiltDeg in 0.0..180.0&&directionDeg in 0.0..360.0) }
    /** ENU antenna-minus-tip offset, metres. */
    public fun antennaOffsetEnuM():DoubleArray {
        val t=Math.toRadians(tiltDeg);val d=Math.toRadians(directionDeg)
        val horizontal=lengthM*kotlin.math.sin(t)
        return doubleArrayOf(horizontal*kotlin.math.sin(d),horizontal*kotlin.math.cos(d),lengthM*kotlin.math.cos(t))
    }
    /** Reported position in ENU: caller explicitly selects compensated output (the pole tip) or uncompensated
     * output (the antenna). No assumption that a particular ETC state guarantees actual compensated output.
     */
    public fun reportedEnuM(tipEastM:Double,tipNorthM:Double,tipUpM:Double,compensatedOutput:Boolean):DoubleArray {
        val a=doubleArrayOf(tipEastM,tipNorthM,tipUpM)
        require(a.all(Double::isFinite))
        if(!compensatedOutput){val offset=antennaOffsetEnuM();for(i in 0..2)a[i]+=offset[i]}
        require(a.all(Double::isFinite))
        return a
    }
}

/** Named virtual traces, using caller-provided matching GGA sentences. These deliberately
 * exercise tilt state changes and late evidence; they do not model a receiver's firmware.
 */
public object EmlidSimulationScenarios {
    /** GGA then ETC for each of four epochs: setup, active, alignment/bad GNSS, active.
     * The caller supplies exactly four epoch times (centisecond boundaries) and GGA lines, with increasing times.
     */
    @JvmStatic
    public fun tiltLossAndRecovery(times:List<Instant>,gga:List<String>,active:SyntheticEtc):ReceiverScenario {
        require(times.size==4&&gga.size==4&&active.state==EtcStateCode.COMPENSATING)
        require(times.zipWithNext().all{(a,b)->a<b})
        val states=listOf(
            SyntheticEtc(EtcStateCode.SETUP,EtcNotification.NONE,null,null,null,null,null,null),
            active,
            SyntheticEtc(EtcStateCode.ALIGNMENT,EtcNotification.BAD_GNSS,null,null,null,null,null,null),
            active)
        val events=ArrayList<ReceiverScenarioEvent>()
        events.add(ReceiverScenarioEvent(0,1,ReceiverEventKind.CONNECT,null))
        for(i in 0..3){
            val at=10L+1000L*i
            events.add(ReceiverScenarioEvent(at,1,ReceiverEventKind.LINE,gga[i]))
            events.add(ReceiverScenarioEvent(at+10,1,ReceiverEventKind.LINE,EmlidEtcWriter.etc(times[i],states[i])))
        }
        return ReceiverScenario(events)
    }
}
