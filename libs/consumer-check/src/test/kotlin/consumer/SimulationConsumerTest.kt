package consumer

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.PoleUncertainty
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.simulation.*
import io.github.pennstatecs.geokit.receiver.emlid.nmea.ETC
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import io.github.pennstatecs.geokit.receiver.emlid.simulation.EmlidEtcWriter
import io.github.pennstatecs.geokit.receiver.emlid.simulation.SyntheticEtc
import io.github.pennstatecs.geokit.receiver.emlid.simulation.SyntheticPole
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Simulation APIs through the published artifacts, from Kotlin. */
class SimulationConsumerTest {
    private val start=Instant.parse("2026-11-29T12:00:00Z")

    @Test fun `waypoint scenario with correlated noise, bias and outlier writes parseable NMEA`() {
        val sim=WaypointGnss(41.0,-76.0,100.0,11,listOf(GnssWaypoint(0,0.0,0.0,0.0),GnssWaypoint(2000,0.0,20.0,0.0)),
            GnssNoiseModel(0.0,0.0,0.0,3.0,0.0,0.0,0.0))
        val cov=CartesianCovariance(1e-4,1e-4,4e-4,-5e-5,0.0,1e-4)
        val epochs=sim.epochsWithErrors(start,6,500,{4},{1.0},listOf(GnssWaypoint(1000,0.0,0.0,0.1)),cov,
            listOf(GnssWaypoint(1500,0.5,0.0,0.0))).toList()
        val registry=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
        for(e in epochs)for(line in e.nmea(-33.0,14,0.7))assertNotNull(line,registry.parse(line))
        assertEquals(10.0,epochs[0].speedMps!!,0.0);assertEquals(0.0,epochs[0].courseDeg!!,0.0)
        assertNotNull(registry.parse(NmeaWriter.gstFromCovariance(start,null,cov.xx,cov.yy,cov.xy,0.02)))
    }

    @Test fun `trace codec and faults`() {
        val gga=NmeaWriter.gga(start,41.0,-76.0,4,12,0.8,100.0,-33.0,1.0)
        val trace=NmeaFaultSchedule.applyToScenario(ReceiverScenarios.reconnectWithLateLine(gga,gga,gga)){i,_->
            NmeaLineFault(false,0,null,i==4)}
        val text=ReceiverScenarioCodec.encode(trace)
        assertEquals(text,ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(text,maxEvents=7)))
    }

    @Test fun `synthetic ETC round trips through the Emlid parsers`() {
        val registry=DefaultNmeaRegistry.create(requireChecksum=true,extraParsers=EmlidNmea.parsers)
        val etc=SyntheticEtc(EtcStateCode.COMPENSATING,EtcNotification.FAST_MOTION,90.0,45.0,12.5,0.8,0.8,1.1)
        val d=(registry.parse(EmlidEtcWriter.etc(start,etc)) as ETC).decoded
        assertTrue(d.isWellFormed);assertEquals(12.5,d.tiltDeg!!,0.0);assertEquals(EtcNotification.FAST_MOTION,d.notification)
    }

    /** SyntheticPole and geokit-core's PoleUncertainty use the same conventions (tilt from vertical, azimuth clockwise
     * from north): PoleUncertainty's covariance with unit sigmas equals J Jᵀ of SyntheticPole's offset, with J by
     * central differences in (length, tilt rad, azimuth rad). */
    @Test fun `pole geometry agrees with PoleUncertainty`() {
        for((tilt,az) in listOf(5.0 to 30.0,20.0 to 135.0,45.0 to 225.0,80.0 to 315.0,30.0 to 0.5,60.0 to 270.0)){
            val l=1.8;val h=1e-6
            fun f(dl:Double,dt:Double,da:Double)=SyntheticPole(l+dl,tilt+Math.toDegrees(dt),az+Math.toDegrees(da)).antennaOffsetEnuM()
            val cols=listOf(Triple(h,0.0,0.0),Triple(0.0,h,0.0),Triple(0.0,0.0,h)).map{(a,b,c)->
                val p=f(a,b,c);val m=f(-a,-b,-c);DoubleArray(3){(p[it]-m[it])/(2*h)}}
            val jjt=DoubleArray(9){k->(0..2).sumOf{c->cols[c][k/3]*cols[c][k%3]}}
            val reference=PoleUncertainty.tiltedPole(l,tilt,az,1.0,Math.toDegrees(1.0),Math.toDegrees(1.0)).matrix()
            assertArrayEquals("tilt $tilt az $az",reference,jjt,1e-7)
        }
    }
}
