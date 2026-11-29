package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.simulation.NmeaFaultSchedule
import io.github.pennstatecs.geokit.gnss.simulation.NmeaLineFault
import io.github.pennstatecs.geokit.gnss.simulation.ScheduledNmeaLine
import io.github.pennstatecs.geokit.receiver.emlid.nmea.*
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltState
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltTracker
import io.github.pennstatecs.geokit.receiver.emlid.tilt.TiltMatch
import java.time.Instant
import java.util.Locale
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/** Synthetic ETC and pole geometry (verification 2026-11-29). */
class EtcSimulationVerificationTest {
    private val reg=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true,extraParsers=EmlidNmea.parsers)
    private val time=Instant.parse("2026-11-28T19:38:28.80Z")
    private fun fails(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    private fun etc(s:EtcStateCode,n:EtcNotification,vararg v:Double?)=
        SyntheticEtc(s,n,v.getOrNull(0),v.getOrNull(1),v.getOrNull(2),v.getOrNull(3),v.getOrNull(4),v.getOrNull(5))
    private fun parse(line:String)=(reg.parse(line) as ETC).decoded

    @Test fun `generated sentences equal Emlid's published web examples`() {
        val official=javaClass.getResourceAsStream("/nmea/official/emlid_rs4_nmea_format_etc_examples.txt")!!
            .bufferedReader(Charsets.US_ASCII).readLines().filter{it.startsWith("$")}
        val values=doubleArrayOf(172.543,5.621,2.344,1.013,0.993,1.021).toTypedArray()
        val generated=listOf(
            EmlidEtcWriter.etc(null,etc(EtcStateCode.OFF,EtcNotification.TILT_OFF)),
            EmlidEtcWriter.etc(time,etc(EtcStateCode.OFF,EtcNotification.TILT_OFF)),
            EmlidEtcWriter.etc(time,etc(EtcStateCode.SETUP,EtcNotification.NONE)),
            EmlidEtcWriter.etc(time,etc(EtcStateCode.ALIGNMENT,EtcNotification.NONE)),
            EmlidEtcWriter.etc(time,etc(EtcStateCode.COMPENSATING,EtcNotification.NONE,*values)),
            EmlidEtcWriter.etc(time,etc(EtcStateCode.COMPENSATING,EtcNotification.FAST_MOTION,*values)))
        assertEquals(official,generated)
        for(l in generated)assertEquals(NmeaFrameStatus.VALID,NmeaFraming.check(l))
    }

    @Test fun `every state and notification combination either round trips or is rejected`() {
        val values=arrayOf<Double?>(359.25,0.0,180.0,0.0,6.28,12.5)
        var ok=0
        for(s in EtcStateCode.entries)for(n in EtcNotification.entries){
            val valid=s!=EtcStateCode.UNRECOGNIZED&&n!=EtcNotification.UNRECOGNIZED&&(s==EtcStateCode.OFF)==(n==EtcNotification.TILT_OFF)
            val v=if(s==EtcStateCode.COMPENSATING)values else emptyArray()
            if(!valid){fails{etc(s,n,*v)};continue}
            val d=parse(EmlidEtcWriter.etc(time,etc(s,n,*v)))
            assertTrue(d.malformedReason,d.isWellFormed)
            assertEquals(s,d.state);assertEquals(n,d.notification)
            assertEquals(19*3600+38*60+28.8,d.timeOfFixSecondsOfDay!!,0.0)
            if(s==EtcStateCode.COMPENSATING){
                assertEquals(359.25,d.headingDeg!!,0.0);assertEquals(0.0,d.tiltDirectionDeg!!,0.0);assertEquals(180.0,d.tiltDeg!!,0.0)
                // Coefficients are carried as published (dimensionless, ×antenna height → mm), never converted to metres.
                assertEquals(0.0,d.accuracyCoefficientN!!,0.0);assertEquals(6.28,d.accuracyCoefficientE!!,0.0)
                assertEquals(12.5,d.accuracyCoefficientU!!,0.0)
            }else assertNull(d.headingDeg)
            ok++
        }
        assertEquals(17,ok)  // OFF/TILT_OFF + 4 states × 4 notifications
    }

    @Test fun `value limits, missing and extra values, non-finite and extreme numbers`() {
        val c=EtcStateCode.COMPENSATING;val none=EtcNotification.NONE
        assertTrue(parse(EmlidEtcWriter.etc(time,etc(c,none,360.0,360.0,180.0,0.0,0.0,0.0))).isWellFormed)
        fails{etc(c,none,360.0001,0.0,0.0,0.0,0.0,0.0)};fails{etc(c,none,0.0,-1e-9,0.0,0.0,0.0,0.0)}
        fails{etc(c,none,0.0,0.0,180.5,0.0,0.0,0.0)};fails{etc(c,none,0.0,0.0,0.0,-0.001,0.0,0.0)}
        fails{etc(c,none,Double.NaN,0.0,0.0,0.0,0.0,0.0)};fails{etc(c,none,0.0,0.0,0.0,Double.POSITIVE_INFINITY,0.0,0.0)}
        fails{etc(c,none,1.0,2.0,3.0,4.0,5.0)}                       // missing u coefficient
        fails{etc(EtcStateCode.SETUP,none,1.0)}                       // value outside compensating
        fails{etc(EtcStateCode.FATAL_ERROR,EtcNotification.FILTER_FAULT,null,null,null,1.0)}
        fails{etc(EtcStateCode.OFF,none)};fails{etc(EtcStateCode.SETUP,EtcNotification.TILT_OFF)}
        // −0.0 is written 0.0; extreme coefficients stay exact plain decimals within the line limit.
        val d=parse(EmlidEtcWriter.etc(time,etc(c,none,-0.0,1e-300,1e-7,Double.MIN_VALUE,Double.MAX_VALUE,123456789.125)))
        assertEquals(0.0,d.headingDeg!!,0.0);assertEquals(1e-300,d.tiltDirectionDeg!!,0.0);assertEquals(1e-7,d.tiltDeg!!,0.0)
        assertEquals(Double.MIN_VALUE,d.accuracyCoefficientN!!,0.0);assertEquals(Double.MAX_VALUE,d.accuracyCoefficientE!!,0.0)
        assertEquals(123456789.125,d.accuracyCoefficientU!!,0.0)
        val line=EmlidEtcWriter.etc(time,etc(c,none,-0.0,1e-300,1e-7,Double.MIN_VALUE,Double.MAX_VALUE,123456789.125))
        assertFalse(line,line.substringAfter("GNETC").substringBefore('*').contains('E'))  // no scientific notation
        assertTrue(line.length<=NmeaWriter.MAX_LINE_LENGTH)
    }

    @Test fun `centisecond times, empty time and midnight`() {
        val off=etc(EtcStateCode.OFF,EtcNotification.TILT_OFF)
        assertEquals("235959.99",EmlidEtcWriter.etc(Instant.parse("2026-11-28T23:59:59.99Z"),off).split(',')[1])
        assertEquals("000000.00",EmlidEtcWriter.etc(Instant.parse("2026-11-29T00:00:00Z"),off).split(',')[1])
        assertNull(parse(EmlidEtcWriter.etc(null,off)).timeOfFixSecondsOfDay)
        fails{EmlidEtcWriter.etc(Instant.parse("2026-11-28T19:38:28.805Z"),off)}
        fails{EmlidEtcWriter.etc(Instant.parse("2026-11-28T19:38:28.800000001Z"),off)}
    }

    @Test fun `GGA and ETC written for the same instant are associated by the tilt tracker`() {
        val active=etc(EtcStateCode.COMPENSATING,EtcNotification.NONE,10.0,20.0,3.0,1.0,1.0,1.0)
        for(t in listOf(time,Instant.parse("2026-11-28T23:59:59.99Z"),Instant.parse("2026-11-29T00:00:00Z"))){
            val tracker=EmlidTiltTracker()
            val gga=reg.parse(NmeaWriter.gga(t,41.0,-76.0,4,12,0.8,100.0,-33.0,1.0)) as GGA
            tracker.onEtc(reg.parse(EmlidEtcWriter.etc(t,active)) as ETC,1000)
            val a=tracker.associate(gga,990)
            assertEquals(TiltMatch.MATCHED,a.match);assertEquals(EmlidTiltState.ACTIVE,a.state)
            assertEquals(EtcFields.parseTimeOfDay(gga.timeRaw)!!,a.reading!!.timeOfFixSecondsOfDay!!,0.0)
        }
        // Why the writer refuses to truncate: a GGA at .127 and an ETC truncated to .12 are 7 ms apart (> 5 ms).
        val tracker=EmlidTiltTracker()
        tracker.onEtc(reg.parse(EmlidEtcWriter.etc(Instant.parse("2026-11-28T19:38:28.12Z"),active)) as ETC,1000)
        val late=reg.parse(NmeaWriter.gga(Instant.parse("2026-11-28T19:38:28.127Z"),41.0,-76.0,4,12,0.8,100.0,-33.0,1.0)) as GGA
        assertEquals(TiltMatch.NOT_MATCHED,tracker.associate(late,990).match)
    }

    @Test fun `bad checksums are rejected and output is locale-independent`() {
        val line=EmlidEtcWriter.etc(time,etc(EtcStateCode.COMPENSATING,EtcNotification.BAD_GNSS,1.5,2.5,3.5,0.5,0.25,0.125))
        val corrupted=NmeaFaultSchedule.apply(listOf(ScheduledNmeaLine(0,line))){_,_->NmeaLineFault(false,0,null,true)}.single().line
        assertNull(reg.parse(corrupted))
        val saved=Locale.getDefault()
        try{
            for(tag in listOf("de-DE","ar-EG","hi-IN-u-nu-deva")){
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(line,EmlidEtcWriter.etc(time,etc(EtcStateCode.COMPENSATING,EtcNotification.BAD_GNSS,1.5,2.5,3.5,0.5,0.25,0.125)))
            }
        }finally{Locale.setDefault(saved)}
    }

    @Test fun `pole geometry conventions, quadrants and limits`() {
        val s=sqrt(0.5)
        fun off(l:Double,t:Double,d:Double)=SyntheticPole(l,t,d).antennaOffsetEnuM()
        assertArrayEquals(doubleArrayOf(0.0,0.0,2.0),off(2.0,0.0,123.0),0.0)
        assertArrayEquals(doubleArrayOf(0.0,0.0,0.0),off(0.0,30.0,45.0),0.0)
        assertArrayEquals(doubleArrayOf(0.0,0.0,-2.0),off(2.0,180.0,10.0),1e-15)
        assertArrayEquals(doubleArrayOf(0.0,2.0,0.0),off(2.0,90.0,0.0),1e-15)
        assertArrayEquals(doubleArrayOf(2.0,0.0,0.0),off(2.0,90.0,90.0),1e-15)
        assertArrayEquals(doubleArrayOf(0.0,-2.0,0.0),off(2.0,90.0,180.0),1e-15)
        assertArrayEquals(doubleArrayOf(-2.0,0.0,0.0),off(2.0,90.0,270.0),1e-15)
        assertArrayEquals(off(2.0,90.0,0.0),off(2.0,90.0,360.0),1e-15)
        for((d,sign) in listOf(45.0 to (1 to 1),135.0 to (1 to -1),225.0 to (-1 to -1),315.0 to (-1 to 1))){
            val o=off(2.0,90.0,d)
            assertEquals(sign.first*2*s,o[0],1e-15);assertEquals(sign.second*2*s,o[1],1e-15)
        }
        val big=off(1e300,60.0,30.0);assertTrue(big.all(Double::isFinite))
        assertArrayEquals(doubleArrayOf(0.0,0.0,Double.MAX_VALUE),off(Double.MAX_VALUE,0.0,0.0),0.0)
        fails{SyntheticPole(-0.1,0.0,0.0)};fails{SyntheticPole(Double.POSITIVE_INFINITY,0.0,0.0)};fails{SyntheticPole(1.0,Double.NaN,0.0)}
        fails{SyntheticPole(1.0,180.1,0.0)};fails{SyntheticPole(1.0,-0.1,0.0)};fails{SyntheticPole(1.0,0.0,360.1)}
        fails{SyntheticPole(1.0,0.0,-1.0)};fails{SyntheticPole(1.0,0.0,Double.NaN)}
        // Explicit output reference: compensated = pole tip, uncompensated = antenna, regardless of any ETC state.
        val p=SyntheticPole(1.8,10.0,200.0)
        assertArrayEquals(doubleArrayOf(5.0,6.0,7.0),p.reportedEnuM(5.0,6.0,7.0,true),0.0)
        val o=p.antennaOffsetEnuM()
        assertArrayEquals(doubleArrayOf(5.0+o[0],6.0+o[1],7.0+o[2]),p.reportedEnuM(5.0,6.0,7.0,false),0.0)
        fails{p.reportedEnuM(Double.NaN,0.0,0.0,true)}
        fails{SyntheticPole(Double.MAX_VALUE,0.0,0.0).reportedEnuM(0.0,0.0,Double.MAX_VALUE,false)}
        val copy=p.reportedEnuM(1.0,1.0,1.0,true);copy[0]=99.0
        assertEquals(1.0,p.reportedEnuM(1.0,1.0,1.0,true)[0],0.0)
    }
}
