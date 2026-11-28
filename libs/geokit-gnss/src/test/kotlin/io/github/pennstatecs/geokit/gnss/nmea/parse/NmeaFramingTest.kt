package io.github.pennstatecs.geokit.gnss.nmea.parse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NmeaFramingTest {

    private fun withChecksum(body: String): String {
        var cs = 0
        for (c in body) cs = cs xor c.code
        return "$$body*" + "%02X".format(cs)
    }

    @Test fun `valid, mismatched and malformed lines`() {
        val gga = withChecksum("GNGGA,120000.00,4114.0000,N,07553.0000,W,4,20,0.6,200.0,M,-33.0,M,1.0,0000")
        assertEquals(NmeaFrameStatus.VALID, NmeaFraming.check(gga))
        assertEquals("lower-case hex digits", NmeaFrameStatus.VALID, NmeaFraming.check(gga.dropLast(2) + gga.takeLast(2).lowercase()))
        val tampered = gga.replace(",4,20,", ",5,20,")     // one field changed, checksum kept
        assertEquals(NmeaFrameStatus.CHECKSUM_MISMATCH, NmeaFraming.check(tampered))
        for (bad in listOf("", "\$", "GNGGA,1*00", "\$GNGGA,1", "\$GNGGA,1*0", "\$GNGGA,1*0G", "\$*00",
            "\$GNGGA,1*001", "\$GNGGA,é*00", "\$GNGGA,1\t*00", gga + "\r\n")) {
            assertEquals("'$bad'", NmeaFrameStatus.MALFORMED, NmeaFraming.check(bad))
        }
    }

    @Test fun `address and talker-agnostic formatter`() {
        assertEquals("GNGGA", NmeaFraming.address("\$GNGGA,1,2*00"))
        assertEquals("GPRMC", NmeaFraming.address("\$GPRMC*00"))
        assertNull(NmeaFraming.address("GNGGA,1"))
        assertEquals("GGA", NmeaFraming.formatter("\$GPGGA,1*00"))
        assertEquals("ETC", NmeaFraming.formatter("\$GNETC,1*00"))     // vendor formatters are returned as-is
        assertNull("proprietary", NmeaFraming.formatter("\$PSTMX,1*00"))
        assertNull("non-standard length", NmeaFraming.formatter("\$GPGGAX,1*00"))
        assertNull(NmeaFraming.formatter("not nmea"))
    }

    @Test fun `every line of the recorded Reach captures is well framed with a valid checksum`() {
        for (fixture in listOf("reach_nmea_capture", "reach_nmea_rs2_capture", "reach_nmea_withimu")) {
            val lines = javaClass.getResourceAsStream("/nmea/$fixture.txt")!!.bufferedReader().readLines()
                .map { it.trimEnd('\r') }.filter { it.startsWith("$") }
            assertTrue(fixture, lines.size > 100)
            val bad = lines.filter { NmeaFraming.check(it) != NmeaFrameStatus.VALID }
            assertTrue("$fixture: ${bad.take(3)}", bad.isEmpty())
        }
    }
}
