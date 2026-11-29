package io.github.pennstatecs.geokit.gnss.nmea

import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.nmea.sentence.RMC
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Locale

/** Review 2026-11-28: fixed decimals instead of full double precision. */
class NmeaWriterFormatTest {
    private val t = Instant.parse("2026-11-28T23:59:59.999Z")

    @Test fun `fields use fixed decimals, never full double precision`() {
        val gga = NmeaWriter.gga(t, 41.0, -76.0, 4, 12, 0.85, 229.99999999999997, -33.123456, 1.04)
        val f = gga.substringBefore('*').split(',')
        assertEquals("0.9", f[8]); assertEquals("230.000", f[9]); assertEquals("-33.123", f[11]); assertEquals("1.0", f[13])
        val rmc = NmeaWriter.rmc(t, 41.0, -76.0, true, 1.0, 359.999).substringBefore('*').split(',')
        assertEquals("1.94", rmc[7])                 // 1 m/s = 1.9438... kn
        assertEquals("0.00", rmc[8])                 // 359.999° rounds to 360.00 → 0.00, never 360
    }

    @Test fun `sentences are bounded by the fixed field widths`() {
        // Every field except the 7-decimal coordinates is fixed-width, so a typical RTK GGA stays short.
        val gga = NmeaWriter.gga(t, 41.0, -76.0, 4, 12, 0.9, 229.999999, -33.0, 1.0)
        assertEquals("\$GNGGA,235959.999,4100.0000000,N,07600.0000000,W,4,12,0.9,230.000,M,-33.000,M,1.0,", gga.substringBefore('*'))
    }

    @Test fun `output is locale-independent and round-trips through the registry`() {
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val gga = NmeaWriter.gga(t, 41.5, -76.25, 4, 12, 0.8, 100.5, -30.25, 1.0)
            assertTrue(gga, gga.contains(",0.8,") && gga.contains(",100.500,M,-30.250,M,1.0,"))
            val reg = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true)
            val p = reg.parse(gga) as GGA
            assertEquals(100.5, p.altMsl!!, 0.0); assertEquals(41.5, p.lat!!, 1e-9)
            val r = reg.parse(NmeaWriter.rmc(t, 41.5, -76.25, true, 1.0, 90.0)) as RMC
            assertEquals(t.toEpochMilli() / 10 * 10, r.epochMillis!! / 10 * 10)
        } finally { Locale.setDefault(saved) }
    }

    @Test fun `minute carry and hemispheres`() {
        val f = NmeaWriter.gga(t, -0.99999999999, -0.99999999999, 1, null, null, null, null, null).split(',')
        assertEquals("0100.0000000", f[2]); assertEquals("S", f[3])
        assertEquals("00100.0000000", f[4]); assertEquals("W", f[5])
    }
}
