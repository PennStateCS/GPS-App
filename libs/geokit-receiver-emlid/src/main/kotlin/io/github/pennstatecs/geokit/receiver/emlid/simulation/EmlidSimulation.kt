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
 */
public class SyntheticEtc(
    public val state:EtcStateCode,public val notification:EtcNotification,
    public val headingDeg:Double?,public val tiltDirectionDeg:Double?,public val tiltDeg:Double?,
    public val coefficientN:Double?,public val coefficientE:Double?,public val coefficientU:Double?
) {
    init { require(EtcFields.decode(null,fields()).isWellFormed){"Invalid synthetic ETC fields"}
        require(state!=EtcStateCode.UNRECOGNIZED&&notification!=EtcNotification.UNRECOGNIZED) }
    internal fun fields():List<String> = listOf(
        state.code?.toString().orEmpty(),notification.code?.toString()?.padStart(2,'0').orEmpty(),
        headingDeg?.toString().orEmpty(),tiltDirectionDeg?.toString().orEmpty(),tiltDeg?.toString().orEmpty(),
        coefficientN?.toString().orEmpty(),coefficientE?.toString().orEmpty(),coefficientU?.toString().orEmpty())
}

/** Offline documented GNETC sentence generation. UTC is truncated to centiseconds.
 * Use matching centisecond GGA epochs; null time represents an empty time field.
 */
public object EmlidEtcWriter {
    private val utc=DateTimeFormatter.ofPattern("HHmmss.SS",Locale.ROOT).withZone(ZoneOffset.UTC)
    public fun etc(time:Instant?,data:SyntheticEtc):String =
        NmeaWriter.frame((listOf("GNETC",time?.let{utc.format(it)}.orEmpty())+data.fields()).joinToString(","))
}

/** Synthetic pole geometry in a caller-defined local ENU frame. Direction is clockwise
 * from north, tilt from vertical, length from pole tip to antenna. This is geometry,
 * not an emulation of proprietary firmware, phase-centre calibration or tilt accuracy.
 */
public class SyntheticPole(public val lengthM:Double,public val tiltDeg:Double,public val directionDeg:Double) {
    init { require(lengthM.isFinite()&&lengthM>=0&&tiltDeg in 0.0..180.0&&directionDeg in 0.0..360.0) }
    /** ENU antenna-minus-tip offset, metres. */
    public fun antennaOffsetEnuM():DoubleArray {
        val t=Math.toRadians(tiltDeg);val d=Math.toRadians(directionDeg)
        val horizontal=lengthM*kotlin.math.sin(t)
        return doubleArrayOf(horizontal*kotlin.math.sin(d),horizontal*kotlin.math.cos(d),lengthM*kotlin.math.cos(t))
    }
    /** Reported position in ENU: caller explicitly selects compensated output.
     * No assumption that a particular ETC state guarantees actual compensated output.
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
     * The caller supplies exactly four epoch times and GGA lines, with increasing receive times.
     */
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
