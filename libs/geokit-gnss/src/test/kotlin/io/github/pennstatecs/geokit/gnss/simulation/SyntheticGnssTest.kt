package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.nmea.sentence.RMC
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class SyntheticGnssTest {
    private val start=Instant.parse("2026-11-28T23:59:59Z")
    @Test fun knownChecksum() {
        val body="GPGLL,4916.45,N,12311.12,W,225444,A"
        assertEquals("$"+body+"*31",NmeaWriter.frame(body))
    }
    @Test fun writerRoundTrip() {
        val registry=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
        val g=NmeaWriter.gga(start,-41.2,176.1,4,12,.8,100.0,-30.0,1.0)
        assertEquals(NmeaFrameStatus.VALID,NmeaFraming.check(g))
        val p=registry.parse(g) as GGA
        assertEquals(-41.2,p.lat!!,1e-8);assertEquals(176.1,p.lon!!,1e-8)
        assertEquals(100.0,p.altMsl!!,1e-12);assertEquals(-30.0,p.geoidSeparation!!,1e-12)
        val r=registry.parse(NmeaWriter.rmc(start.plusSeconds(2),-41.2,176.1,true,1.0,90.0)) as RMC
        assertEquals(start.plusSeconds(2).toEpochMilli(),r.epochMillis)
    }
    @Test fun deterministicReplayAndQualityLoss() {
        val s=SyntheticGnss(41.0,-76.0,100.0,42L)
        val epochs=s.epochs(start,4,1000,1.0,0.0,0.0,.01,.01,.02,{if(it==2)0 else 4},{if(it>=2)null else 1.0})
        val a=epochs.toList();val b=epochs.toList()
        assertEquals(a.map{it.nmea(-30.0,12,.8)},b.map{it.nmea(-30.0,12,.8)})
        assertNull(a[2].latitudeDeg);assertNull(a[2].ellipsoidalHeightM)
        assertEquals(start.plusSeconds(3),a.last().time)
        assertTrue(a[0].nmea(-30.0,12,.8).all{NmeaFraming.check(it)==NmeaFrameStatus.VALID})
    }
}
