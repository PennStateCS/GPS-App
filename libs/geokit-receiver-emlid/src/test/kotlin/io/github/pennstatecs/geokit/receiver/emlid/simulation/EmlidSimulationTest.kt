package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec
import io.github.pennstatecs.geokit.receiver.emlid.nmea.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class EmlidSimulationTest {
    private val active=SyntheticEtc(EtcStateCode.COMPENSATING,EtcNotification.NONE,172.543,5.621,2.344,1.013,.993,1.021)
    private val time=Instant.parse("2026-11-28T19:38:28.800Z")
    @Test fun officialExampleAndRoundTrip(){
        val line=EmlidEtcWriter.etc(time,active)
        // *5E as on Emlid's web page (and independently recomputed); the PDF's *4C is a misprint.
        assertEquals("$"+"GNETC,193828.80,30,00,172.543,5.621,2.344,1.013,0.993,1.021*5E",line)
        val registry=DefaultNmeaRegistry.create(requireChecksum=true,extraParsers=EmlidNmea.parsers)
        val parsed=registry.parse(line) as ETC
        assertTrue(parsed.decoded.isWellFormed)
        assertEquals(EtcStateCode.COMPENSATING,parsed.decoded.state)
        assertEquals(2.344,parsed.decoded.tiltDeg!!,1e-12)
    }
    @Test fun tiltOffAndInvalidValues(){
        val off=SyntheticEtc(EtcStateCode.OFF,EtcNotification.TILT_OFF,null,null,null,null,null,null)
        assertEquals("$"+"GNETC,193828.80,,,,,,,,*58",EmlidEtcWriter.etc(time,off))  // web page; PDF misprints *6D
        assertTrue(runCatching{SyntheticEtc(EtcStateCode.COMPENSATING,EtcNotification.NONE,null,null,null,null,null,null)}.isFailure)
    }
    @Test fun poleGeometry(){
        val p=SyntheticPole(2.0,30.0,90.0)
        assertArrayEquals(doubleArrayOf(1.0,0.0,kotlin.math.sqrt(3.0)),p.antennaOffsetEnuM(),1e-12)
        assertArrayEquals(doubleArrayOf(10.0,20.0,30.0),p.reportedEnuM(10.0,20.0,30.0,true),0.0)
        assertArrayEquals(doubleArrayOf(11.0,20.0,30.0+kotlin.math.sqrt(3.0)),p.reportedEnuM(10.0,20.0,30.0,false),1e-12)
    }
    @Test fun tiltLossTrace(){
        val times=(0..3).map{time.plusSeconds(it.toLong())}
        val trace=EmlidSimulationScenarios.tiltLossAndRecovery(times,List(4){"$"+"GNGGA,example"},active)
        val registry=DefaultNmeaRegistry.create(requireChecksum=true,extraParsers=EmlidNmea.parsers)
        val states=trace.events.mapNotNull{it.line?.let{line->registry.parse(line) as? ETC}?.decoded?.state}
        assertEquals(listOf(EtcStateCode.SETUP,EtcStateCode.COMPENSATING,EtcStateCode.ALIGNMENT,EtcStateCode.COMPENSATING),states)
        assertEquals(ReceiverScenarioCodec.encode(trace),ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(ReceiverScenarioCodec.encode(trace))))
    }
}
