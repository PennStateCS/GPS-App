package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GST
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ExtendedSimulationTest {
    private val start=Instant.parse("2026-11-28T12:00:00Z")
    private val route=listOf(GnssWaypoint(0,0.0,0.0,0.0),GnssWaypoint(1000,10.0,0.0,0.0),
        GnssWaypoint(2000,10.0,10.0,0.0))
    @Test fun waypointVelocityAndOutage() {
        val s=WaypointGnss(41.0,-76.0,100.0,42,route,GnssNoiseModel(0.0,0.0,0.0,0.0,0.0,0.0,0.0))
        val a=s.epochs(start,5,500,{if(it==1)0 else 4},{null}).toList()
        assertEquals(90.0,a[0].courseDeg!!,0.0)
        assertNull(a[1].latitudeDeg)
        assertEquals(0.0,a[2].courseDeg!!,0.0)
        assertEquals(10.0,a[2].speedMps!!,0.0)
        assertEquals(0.0,a[4].speedMps!!,0.0)
        assertNull(a[4].courseDeg)
    }
    @Test fun correlatedScenarioIsRepeatable() {
        val s=WaypointGnss(41.0,-76.0,100.0,42,route,GnssNoiseModel(.1,.2,.3,5.0,.01,0.0,0.0))
        val seq=s.epochs(start,20,200,{4},{1.0})
        assertEquals(seq.map{it.nmea(-30.0,12,.8)}.toList(),seq.map{it.nmea(-30.0,12,.8)}.toList())
    }
    @Test fun gstRoundTrip() {
        val line=NmeaWriter.gst(start,null,.2,.1,45.0,.15,.16,.3)
        val p=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true).parse(line) as GST
        assertEquals(.2,p.stdDevMajor!!,1e-12)
        assertEquals(.16,p.stdDevLon!!,1e-12)
        assertNull(p.rmsStdDev)
    }
    @Test fun faultsReorderDuplicateDropAndCorrupt() {
        val a=NmeaWriter.frame("GNGST,120000,,,,,,,")
        val input=(0..3).map{ScheduledNmeaLine(it*10L,a)}
        val out=NmeaFaultSchedule.apply(input){i,_->
            when(i){
                0->NmeaLineFault(false,50,null,false)
                1->NmeaLineFault(true,0,null,false)
                2->NmeaLineFault(false,0,5,true)
                else->NmeaLineFault(false,0,null,false)
            }
        }
        assertEquals(listOf(20L,25L,30L,50L),out.map{it.elapsedMs})
        assertNotEquals(a,out[0].line);assertEquals(out[0].line,out[1].line)
        assertEquals(a,out[2].line)
        assertNull(DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true).parse(out[0].line))
    }
}
