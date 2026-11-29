package io.github.pennstatecs.geokit.gnss.nmea

import io.github.pennstatecs.geokit.gnss.link.BoundedNmeaLines
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GST
import io.github.pennstatecs.geokit.gnss.nmea.sentence.RMC
import java.time.Instant
import java.util.Locale
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

/** NmeaWriter GGA/RMC/GST against published sentences, the strict registry and edge cases (verification 2026-11-29). */
class NmeaWriterVerificationTest {
    private val reg=DefaultNmeaRegistry.create(verifyChecksum=true,requireChecksum=true)
    private val t=Instant.parse("2026-11-28T12:35:19Z")
    private fun fails(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    private fun fields(line:String)=line.substringBefore('*').split(',')

    @Test fun `checksums of published sentences`() {
        // Widely published NMEA examples with their printed checksums.
        for(line in listOf("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47",
            "\$GPRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W*6A",
            "\$GPGLL,4916.45,N,12311.12,W,225444,A*31")){
            assertEquals(line,NmeaWriter.frame(line.substring(1,line.length-3)))
            assertEquals(NmeaFrameStatus.VALID,NmeaFraming.check(line))
        }
        fails{NmeaWriter.frame("")};fails{NmeaWriter.frame(",x")};fails{NmeaWriter.frame("GPXXX,a*b")}
        fails{NmeaWriter.frame("GPXXX,é")};fails{NmeaWriter.frame("GPXXX,\t")}
    }

    @Test fun `coordinates round trip at boundaries, with minute carry and hemispheres`() {
        val half=0.5e-7/60  // half a unit of the 7th decimal of a minute, in degrees
        val cases=listOf(0.0 to 0.0,-0.0 to -0.0,90.0 to 180.0,-90.0 to -180.0,45.999999999999 to -0.000000001,
            -12.3456789012 to 123.456789012,1e-12 to -1e-12,59.99999999/60 to -(59.999999996/60),89.99999999999 to 179.99999999999)
        for((lat,lon) in cases){
            val line=NmeaWriter.gga(t,lat,lon,4,12,0.8,1.0,-2.0,1.5)
            val g=reg.parse(line) as GGA
            assertEquals("$lat",lat,g.lat!!,half+1e-15);assertEquals("$lon",lon,g.lon!!,half+1e-15)
            val f=fields(line)
            assertTrue(line,f[2].substringAfter('.').length==7&&f[2].substring(2,4).toInt()<60)
            assertTrue(line,f[4].substringAfter('.').length==7&&f[4].substring(3,5).toInt()<60)
            val r=reg.parse(NmeaWriter.rmc(t,lat,lon,true,null,null)) as RMC
            assertEquals(g.lat!!,r.lat!!,0.0);assertEquals(g.lon!!,r.lon!!,0.0)
        }
        assertEquals(listOf("9000.0000000","N","18000.0000000","E"),fields(NmeaWriter.gga(t,90.0,180.0,1,null,null,null,null,null)).subList(2,6))
        assertEquals(listOf("0100.0000000","N","00059.9999999","W"),
            fields(NmeaWriter.gga(t,59.999999996/60,-(59.99999994/60),1,null,null,null,null,null)).subList(2,6))
        fails{NmeaWriter.gga(t,90.0000001,0.0,1,null,null,null,null,null)}
        fails{NmeaWriter.gga(t,0.0,Double.NaN,1,null,null,null,null,null)}
        fails{NmeaWriter.gga(t,null,0.0,1,null,null,null,null,null)}
    }

    @Test fun `UTC milliseconds are truncated and midnight is exact`() {
        assertEquals("120000.999",fields(NmeaWriter.gga(Instant.parse("2026-11-28T12:00:00.9999Z"),null,null,0,null,null,null,null,null))[1])
        assertEquals("235959.999",fields(NmeaWriter.gga(Instant.parse("2026-11-28T23:59:59.999999Z"),null,null,0,null,null,null,null,null))[1])
        val r=fields(NmeaWriter.rmc(Instant.parse("2026-11-28T23:59:59.999999Z"),null,null,false,null,null))
        assertEquals("281126",r[9])
        val midnight=Instant.parse("2026-11-29T00:00:00Z")
        val p=reg.parse(NmeaWriter.rmc(midnight,null,null,false,null,null)) as RMC
        assertEquals("000000.000",p.timeRaw);assertEquals("291126",p.dateRaw);assertEquals(midnight.toEpochMilli(),p.epochMillis)
    }

    @Test fun `quality zero, missing fields and correction age`() {
        val q0=fields(NmeaWriter.gga(t,null,null,0,0,null,null,null,null))
        assertEquals(listOf("\$GNGGA","123519.000","","","","","0","00","","","","","","",""),q0)
        fails{NmeaWriter.gga(t,1.0,1.0,0,null,null,null,null,null)}
        fails{NmeaWriter.gga(t,null,null,0,null,null,10.0,null,null)}
        fails{NmeaWriter.gga(t,null,null,4,null,null,null,null,null)}
        val g=reg.parse(NmeaWriter.gga(t,1.0,2.0,4,null,null,null,null,0.04)) as GGA
        assertEquals(0.0,g.diffAge!!,0.0);assertNull(g.hdop);assertNull(g.satsUsed);assertNull(g.altMsl)
        assertEquals("1.1",fields(NmeaWriter.gga(t,1.0,2.0,4,null,null,null,null,1.05))[13])
        fails{NmeaWriter.gga(t,1.0,2.0,4,null,null,null,null,-0.1)}
        fails{NmeaWriter.gga(t,1.0,2.0,9,null,null,null,null,null)};fails{NmeaWriter.gga(t,1.0,2.0,4,100,null,null,null,null)}
        fails{NmeaWriter.gga(t,1.0,2.0,4,-1,null,null,null,null)};fails{NmeaWriter.gga(t,1.0,2.0,4,1,0.0,null,null,null)}
        fails{NmeaWriter.gga(t,1.0,2.0,4,1,Double.NaN,null,null,null)};fails{NmeaWriter.gga(t,1.0,2.0,4,1,null,Double.POSITIVE_INFINITY,null,null)}
        for(q in 1..8)assertEquals(q,(reg.parse(NmeaWriter.gga(t,1.0,2.0,q,null,null,null,null,null)) as GGA).fixQuality)
    }

    @Test fun `RMC knots, course normalisation and year limits`() {
        fun f(speed:Double?,course:Double?)=fields(NmeaWriter.rmc(t,1.0,2.0,true,speed,course))
        assertEquals("1.00",f(1852.0/3600,null)[7]);assertEquals("0.00",f(0.0,null)[7])
        assertEquals("0.00",f(null,359.995)[8]);assertEquals("359.99",f(null,359.994)[8]);assertEquals("0.00",f(null,-0.0)[8])
        assertEquals("180.00",f(null,180.0)[8])
        fails{f(null,360.0)};fails{f(null,-1e-9)};fails{f(-0.1,null)};fails{f(Double.NaN,null)}
        val r=reg.parse(NmeaWriter.rmc(t,1.0,2.0,true,10.0,45.5)) as RMC
        assertEquals(10.0/(1852.0/3600),r.speedKnots!!,0.005);assertEquals(45.5,r.courseDeg!!,0.0)
        for(edge in listOf("1969-01-01T00:00:00Z","2068-12-31T23:59:59.999Z")){
            val i=Instant.parse(edge)
            assertEquals(i.toEpochMilli(),(reg.parse(NmeaWriter.rmc(i,null,null,false,null,null)) as RMC).epochMillis)
        }
        fails{NmeaWriter.rmc(Instant.parse("1968-12-31T23:59:59Z"),null,null,false,null,null)}
        fails{NmeaWriter.rmc(Instant.parse("2069-01-01T00:00:00Z"),null,null,false,null,null)}
        fails{NmeaWriter.rmc(t,1.0,2.0,false,null,null)};fails{NmeaWriter.rmc(t,null,null,true,null,null)}
    }

    @Test fun `output is identical in every default locale`() {
        val saved=Locale.getDefault()
        val lines=ArrayList<List<String>>()
        try{
            for(tag in listOf("en-US","de-DE","fr-FR","ar-EG","hi-IN-u-nu-deva","th-TH-u-nu-thai","tr-TR")){
                Locale.setDefault(Locale.forLanguageTag(tag))
                lines.add(listOf(NmeaWriter.gga(t,-41.5,-76.25,4,12,0.8,100.5,-30.25,1.0),
                    NmeaWriter.rmc(t,-41.5,-76.25,true,1.5,271.25),NmeaWriter.gst(t,0.5,0.2,0.1,45.0,0.15,0.16,0.3)))
            }
        }finally{Locale.setDefault(saved)}
        assertEquals(1,lines.toSet().size)
        assertTrue(lines[0].all{l->l.all{it in ' '..'~'}})
    }

    @Test fun `GST fields, orientation, absent and rounded-to-zero sigmas`() {
        val p=reg.parse(NmeaWriter.gst(t,0.5,0.2,0.1,179.995,0.15,0.16,0.3)) as GST
        assertEquals(0.5,p.rmsStdDev!!,0.0);assertEquals(0.2,p.stdDevMajor!!,0.0);assertEquals(0.1,p.stdDevMinor!!,0.0)
        assertEquals(180.0,p.orientationDeg!!,0.0);assertEquals(0.15,p.stdDevLat!!,0.0);assertEquals(0.16,p.stdDevLon!!,0.0)
        assertEquals(0.3,p.stdDevAlt!!,0.0)
        assertEquals(listOf("\$GNGST","123519.000","","","","","","",""),fields(NmeaWriter.gst(t,null,null,null,null,null,null,null)))
        assertEquals("0.0001",fields(NmeaWriter.gst(t,null,null,null,null,0.00005,null,null))[6])
        fails{NmeaWriter.gst(t,null,null,null,null,0.00004,null,null)};fails{NmeaWriter.gst(t,0.0,null,null,null,null,null,null)}
        fails{NmeaWriter.gst(t,null,0.1,0.2,null,null,null,null)};fails{NmeaWriter.gst(t,null,null,null,180.01,null,null,null)}
        fails{NmeaWriter.gst(t,null,null,null,-0.5,null,null,null)};fails{NmeaWriter.gst(t,null,null,null,null,null,-1.0,null)}
        // Deliberately misleading reported accuracy is allowed (only major ≥ minor is enforced).
        assertEquals(NmeaFrameStatus.VALID,NmeaFraming.check(NmeaWriter.gst(t,null,0.01,0.01,0.0,5.0,5.0,9.0)))
    }

    @Test fun `GST from a covariance is consistent with its ellipse`() {
        val s=sin(Math.toRadians(30.0));val c=cos(Math.toRadians(30.0))
        // Major sigma 2 at bearing 30°, minor sigma 1: C = 4 u uᵀ + v vᵀ with u = (sin 30, cos 30) in (E, N).
        val e=4*s*s+c*c;val n=4*c*c+s*s;val en=3*s*c
        val p=reg.parse(NmeaWriter.gstFromCovariance(t,null,e,n,en,0.05)) as GST
        assertEquals(2.0,p.stdDevMajor!!,0.0);assertEquals(1.0,p.stdDevMinor!!,0.0);assertEquals(30.0,p.orientationDeg!!,0.0)
        assertEquals(sqrt(n),p.stdDevLat!!,5e-5);assertEquals(sqrt(e),p.stdDevLon!!,5e-5);assertEquals(0.05,p.stdDevAlt!!,0.0)
        val circular=fields(NmeaWriter.gstFromCovariance(t,0.3,1.0,1.0,0.0,null))
        assertEquals(listOf("0.3000","1.0000","1.0000","","1.0000","1.0000",""),circular.subList(2,9))
        val east=reg.parse(NmeaWriter.gstFromCovariance(t,null,4.0,1.0,0.0,null)) as GST
        assertEquals(90.0,east.orientationDeg!!,0.0)
        fails{NmeaWriter.gstFromCovariance(t,null,1.0,1.0,1.0,null)}   // rank one: minor axis 0 cannot be written
        fails{NmeaWriter.gstFromCovariance(t,null,1.0,1.0,1.5,null)}   // not PSD
    }

    @Test fun `line length limit matches the bounded TCP reader`() {
        val longest=NmeaWriter.frame("GPTXT,"+"A".repeat(NmeaWriter.MAX_LINE_LENGTH-10))
        assertEquals(NmeaWriter.MAX_LINE_LENGTH,longest.length)
        fails{NmeaWriter.frame("GPTXT,"+"A".repeat(NmeaWriter.MAX_LINE_LENGTH-9))}
        val reader=BoundedNmeaLines(java.io.StringReader(longest+"\r\n"+longest+"A\r\n"))
        assertEquals(longest,reader.readLine());assertEquals("",reader.readLine())  // one more character is discarded
        // Oversized numeric values still produce bounded lines (or are rejected), never a silent truncation.
        val big=NmeaWriter.gga(t,1.0,2.0,4,12,1e6,1e300,-1e300,1e300)
        assertTrue(big.length<=NmeaWriter.MAX_LINE_LENGTH)
        assertEquals(1e300,(reg.parse(big) as GGA).altMsl!!,1e285)
        // A typical RTK GGA is far below the limit; with 7-decimal minutes it can exceed NMEA's 82 characters.
        assertTrue(NmeaWriter.gga(t,-41.5,-176.25,4,12,0.8,1234.5,-30.25,1.0).length in 83..100)
    }
}
