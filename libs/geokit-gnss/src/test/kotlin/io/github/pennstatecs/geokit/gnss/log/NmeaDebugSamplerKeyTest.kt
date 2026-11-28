package io.github.pennstatecs.geokit.gnss.log

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Line filtering and per-kind keys of [NmeaDebugSampler] (GSA per system id, GSV per signal, blank header). */
class NmeaDebugSamplerKeyTest {

    private class Traces : GnssLogger {
        val traces = mutableListOf<String>()
        override val enabled = true
        override fun d(tag: String, message: String) {}
        override fun i(tag: String, message: String) {}
        override fun w(tag: String, message: String, throwable: Throwable?) {}
        override fun e(tag: String, message: String, throwable: Throwable?) {}
        override fun diagnostic(tag: String, message: String, level: DiagnosticLevel, throwable: Throwable?) {}
        override fun isDue(key: String, intervalMs: Long) = true
        override fun trace(area: String, message: String) { traces += message }
    }

    @After fun tearDown() = GnssLog.uninstall()

    @Test
    fun `short, non-dollar and comma-less lines are ignored, kinds are keyed separately`() {
        val t = Traces().also { GnssLog.install(it) }
        var now = 1L
        val s = NmeaDebugSampler("a", intervalMs = 10L) { now }
        s.accept("\$GPGGA")                      // shorter than 7
        s.accept("GPGGA,1,2,3")                  // no '$'
        s.accept("\$GPGGAXYZ")                   // no comma
        s.accept("\$,GPGGA,1")                   // comma at index 1: empty head is still a key ("other:")
        // GSA keyed by system id (field 18): two systems kept, a repeat of one replaced.
        val gsaGps = "\$GNGSA,A,3,01,02,,,,,,,,,,,1.5,0.9,1.2,1*00"
        val gsaGal = "\$GNGSA,A,3,11,12,,,,,,,,,,,1.5,0.9,1.2,3*00"
        val gsaGps2 = "\$GNGSA,A,3,01,03,,,,,,,,,,,1.5,0.9,1.2,1*00"
        s.accept(gsaGps); s.accept(gsaGal); s.accept(gsaGps2)
        s.accept("\$GNGSA,A,3,01")                // no system id field: its own key
        // GSV first pages keyed per signal id.
        s.accept("\$GPGSV,2,1,08,01,40,90,30,1*00")
        s.accept("\$GPGSV,2,1,08,01,40,90,30,8*00")
        for (tag in listOf("GST", "ZDA", "VTG", "GLL")) s.accept("\$GP$tag,1,2")
        now = 11L
        s.accept("\$GPGGA,1,2,3")                // blank header: no parentheses
        val lines = t.traces.single().lines()
        assertEquals("---- raw sample ----", lines[0])
        assertEquals(
            listOf("\$,GPGGA,1", gsaGps2, gsaGal, "\$GNGSA,A,3,01", "\$GPGSV,2,1,08,01,40,90,30,1*00",
                "\$GPGSV,2,1,08,01,40,90,30,8*00", "\$GPGST,1,2", "\$GPZDA,1,2", "\$GPVTG,1,2", "\$GPGLL,1,2", "\$GPGGA,1,2,3"),
            lines.drop(1),
        )
        // The window restarted: the next dump needs another full interval.
        now = 15L
        s.accept("\$GPGGA,9,9,9")
        assertEquals(1, t.traces.size)
    }
}
