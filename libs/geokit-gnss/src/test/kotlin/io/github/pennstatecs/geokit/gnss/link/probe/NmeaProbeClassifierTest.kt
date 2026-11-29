package io.github.pennstatecs.geokit.gnss.link.probe

import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.SentenceParser
import io.github.pennstatecs.geokit.gnss.nmea.sentence.NmeaSentence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Line classification and verdict precedence of the receiver probe (no sockets). */
class NmeaProbeClassifierTest {

    internal companion object {
        const val GGA_FIX = "\$GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*59"
        const val GGA_NO_FIX = "\$GNGGA,123519,,,,,0,00,,,M,,M,,*75"
        const val RMC_VOID = "\$GNRMC,123519,V,,,,,,,230394,,,N*4F"
        const val RMC_ACTIVE = "\$GNRMC,123519,A,4807.038,N,01131.000,E,022.4,084.4,230394,003.1,W*74"
        const val GSV = "\$GPGSV,1,1,04,01,40,083,46,02,17,308,41,12,07,344,39,14,22,228,45*7A"
        /** The textbook GPGGA checksum on a GNGGA line: well framed, checksum does not match. */
        const val GGA_BAD_CS = "\$GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47"

        fun live(extra: Map<String, SentenceParser<out NmeaSentence>> = emptyMap()): NmeaRegistry =
            DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = extra)

        /** A well-framed line with a correct checksum for [body] (the part between `$` and `*`). */
        fun nmea(body: String): String {
            var cs = 0
            for (c in body) cs = cs xor c.code
            return "$" + body + "*" + "%02X".format(cs)
        }

        /** A vendor-like sentence for injection tests (names no real vendor). */
        data class Xyz(override val talker: String, val payload: String) : NmeaSentence { override val tag: String = "XYZ" }
        object XyzParser : SentenceParser<Xyz> {
            override val tag: String = "XYZ"
            override fun parse(talker: String, fields: List<String>): Xyz? = fields.getOrNull(1)?.let { Xyz(talker, it) }
        }
    }

    private fun verdict(registry: NmeaRegistry = live(), vararg lines: String): NmeaProbeVerdict {
        val c = NmeaProbeClassifier(registry)
        lines.forEach { c.offer(it) }
        return c.verdict()
    }

    @Test fun `position sentences`() {
        val c = NmeaProbeClassifier(live())
        assertEquals(NmeaLineClass.POSITION, c.offer(GGA_FIX))
        assertEquals(NmeaLineClass.POSITION, c.offer("$RMC_ACTIVE\r"))
        assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, c.verdict())
        assertEquals(2, c.counters.positionSentences)
        assertTrue(c.verdict().reachable)
    }

    @Test fun `explicit no position and position-free sentences are valid NMEA without a position`() {
        val c = NmeaProbeClassifier(live())
        assertEquals(NmeaLineClass.EXPLICIT_NO_POSITION, c.offer(GGA_NO_FIX))
        assertEquals(NmeaLineClass.EXPLICIT_NO_POSITION, c.offer(RMC_VOID))
        assertEquals(NmeaLineClass.NO_POSITION_INFO, c.offer(GSV))
        assertTrue(c.sawExplicitNoPosition)
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, c.verdict())
        assertTrue(c.verdict().reachable)
        assertEquals(3, c.counters.validSentences)
        // A position that follows still wins.
        assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, verdict(live(), GSV, GGA_NO_FIX, GGA_FIX))
    }

    @Test fun `framing, checksum and parser support are told apart`() {
        val c = NmeaProbeClassifier(live())
        assertEquals(NmeaLineClass.BAD_CHECKSUM, c.offer(GGA_BAD_CS))
        assertEquals(NmeaLineClass.UNRECOGNISED, c.offer(nmea("GPXYZ,1,2")))
        for (bad in listOf("\$hello world", "$", "\$\$\$", GGA_FIX.dropLast(10), "$GGA_FIX junk", "\$GNGGA*00",
                GGA_FIX.dropLast(3), GGA_FIX.dropLast(1), GGA_FIX.dropLast(2) + "ZZ", nmea("gngga,1"), nmea("GN,1"),
                nmea("GNGGAXXXXXX,1"), "\$GNGGA,1\u0001*00")) {
            assertEquals(bad, NmeaLineClass.MALFORMED, c.offer(bad))
        }
        assertEquals(NmeaLineClass.NON_NMEA, c.offer("Ó\u0000\u0013>"))
        assertEquals(NmeaLineClass.EMPTY, c.offer("  \r"))
        val n = c.counters
        assertEquals(1, n.badChecksumLines); assertEquals(1, n.unrecognisedSentences); assertEquals(13, n.malformedLines)
        assertEquals(1, n.nonNmeaLines); assertEquals(16, n.lines); assertEquals(0, n.validSentences)
    }

    @Test fun `verdict precedence among failures`() {
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, verdict(live(), "binary", "\$x", GGA_BAD_CS, nmea("GPXYZ,1")))
        assertEquals(NmeaProbeVerdict.BAD_CHECKSUM, verdict(live(), "binary", "\$x", GGA_BAD_CS))
        assertEquals(NmeaProbeVerdict.MALFORMED_NMEA, verdict(live(), "binary", "\$x"))
        assertEquals(NmeaProbeVerdict.NON_NMEA_DATA, verdict(live(), "binary"))
        assertEquals(NmeaProbeVerdict.CONNECTED_NO_DATA, verdict(live()))
        assertEquals(NmeaProbeVerdict.CONNECTED_NO_DATA, verdict(live(), "", "  "))
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, verdict(live(), "\$garbage", "binary", GSV, GGA_BAD_CS))
        for (v in NmeaProbeVerdict.entries) assertEquals(v.name,
            v == NmeaProbeVerdict.NMEA_WITH_POSITION || v == NmeaProbeVerdict.NMEA_WITHOUT_POSITION, v.reachable)
    }

    @Test fun `truncated lines are overlong and never parsed`() {
        val c = NmeaProbeClassifier(live())
        assertEquals(NmeaLineClass.MALFORMED, c.offer(GGA_FIX, truncated = true))
        assertEquals(NmeaLineClass.NON_NMEA, c.offer("AAAA", truncated = true))
        assertEquals(2, c.counters.overlongLines)
        assertEquals(0, c.counters.validSentences)
    }

    @Test fun `vendor sentences count only through the injected registry`() {
        val line = nmea("GNXYZ,hello")
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, verdict(live(), line))
        val c = NmeaProbeClassifier(live(mapOf("XYZ" to XyzParser)))
        assertEquals(NmeaLineClass.NO_POSITION_INFO, c.offer(line))
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, c.verdict())
        assertFalse(c.sawExplicitNoPosition)
    }

    @Test fun `a custom registry decides parser support`() {
        val gsvOnly = NmeaRegistry(mapOf("GSV" to DefaultNmeaRegistry.standardParsers().getValue("GSV")),
            verifyChecksum = true, requireChecksum = true)
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, verdict(gsvOnly, GGA_FIX))
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, verdict(gsvOnly, GGA_FIX, GSV))
    }

    @Test fun `a throwing extra parser is unrecognised, not a crash`() {
        val boom = object : SentenceParser<Xyz> {
            override val tag = "XYZ"
            override fun parse(talker: String, fields: List<String>): Xyz = throw IllegalStateException("boom")
        }
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, verdict(live(mapOf("XYZ" to boom)), nmea("GNXYZ,1")))
    }
}
