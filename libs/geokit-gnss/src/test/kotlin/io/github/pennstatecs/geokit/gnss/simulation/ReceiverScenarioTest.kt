package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.local.LocalEnu
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ReceiverScenarioTest {
    @Test fun traceRoundTripPreservesLateGenerationAndBadChecksum(){
        val trace=ReceiverScenarios.reconnectWithLateLine("$"+"GNGGA,1*00","$"+"GNGST,1*00","$"+"GNGGA,2*00")
        val encoded=ReceiverScenarioCodec.encode(trace)
        val decoded=ReceiverScenarioCodec.decode(encoded)
        assertEquals(encoded,ReceiverScenarioCodec.encode(decoded))
        val generations=mutableListOf<Long>()
        decoded.replay{if(it.kind==ReceiverEventKind.LINE)generations.add(it.generation)}
        assertEquals(listOf(1L,1L,2L),generations)
        assertTrue(runCatching{ReceiverScenarioCodec.decode(encoded.replace("35\t1","5\t1"))}.isFailure)
    }
    @Test fun biasStepsPersistAcrossNoFix(){
        val sim=WaypointGnss(41.0,-76.0,100.0,1,listOf(GnssWaypoint(0,0.0,0.0,0.0)),
            GnssNoiseModel(0.0,0.0,0.0,0.0,0.0,0.0,0.0))
        val a=sim.epochsWithErrors(Instant.EPOCH,4,1000,{if(it==1)0 else 4},{null},
            listOf(GnssWaypoint(1000,0.0,0.0,2.0)),null).toList()
        assertNull(a[1].latitudeDeg)
        assertEquals(102.0,a[2].ellipsoidalHeightM!!,1e-7)
        assertEquals(102.0,a[3].ellipsoidalHeightM!!,1e-7)
        assertEquals(0.0,a[3].speedMps!!,0.0)
    }
    @Test fun singularCrossAxisNoiseIsRepeatable(){
        val sim=WaypointGnss(41.0,-76.0,100.0,1,listOf(GnssWaypoint(0,0.0,0.0,0.0)),
            GnssNoiseModel(0.0,0.0,0.0,2.0,0.0,0.0,0.0))
        val cov=CartesianCovariance(1.0,1.0,0.0,1.0,0.0,0.0)
        val seq=sim.epochsWithErrors(Instant.EPOCH,20,100,{4},{null},emptyList(),cov)
        assertEquals(seq.map{it.nmea(0.0,10,1.0)}.toList(),seq.map{it.nmea(0.0,10,1.0)}.toList())
        assertTrue(seq.map{it.latitudeDeg}.toSet().size>1)
    }
}
