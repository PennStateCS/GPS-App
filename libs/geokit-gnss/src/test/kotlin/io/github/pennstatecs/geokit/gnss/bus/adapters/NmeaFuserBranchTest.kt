package io.github.pennstatecs.geokit.gnss.bus.adapters

import io.github.pennstatecs.geokit.gnss.log.DiagnosticLevel
import io.github.pennstatecs.geokit.gnss.log.GnssLog
import io.github.pennstatecs.geokit.gnss.log.GnssLogger
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.sqrt

/**
 * Branch-level behaviour of [NmeaFuser] not reached by the scenario tests: constellation keys for
 * combined GSA, talker aliases, multi-signal GSV merging, accuracy sources, GST hold release by the
 * next epoch's RMC/ZDA, date sources when GGA has no time, and the debug trace. Expected values follow
 * the documented rules (KDoc of the fuser) and NMEA 4.10 signal IDs; accuracy uses the documented
 * 68 % formula 1.515 sqrt((s1^2 + s2^2) / 2).
 */
class NmeaFuserBranchTest {

    private var now = 1_000_000L
    private val fixes = mutableListOf<Fix>()
    private val gsv = mutableListOf<GsvMessage>()
    private val fuser = NmeaFuser(
        Provider.EXTERNAL_TCP,
        DefaultNmeaRegistry.create(verifyChecksum = false),
        onFix = { fixes += it },
        onGsv = { gsv += it },
        clock = { now },
    )

    @After fun tearDown() = GnssLog.uninstall()

    private fun gga(time: String, quality: Int = 4, sats: String = "08", hdop: String = "0.9", geoid: String = "46.9") =
        "\$GNGGA,$time,4807.038,N,01131.000,E,$quality,$sats,$hdop,545.4,M,$geoid,M,1.0,0001"

    @Test
    fun `combined GN GSA maps every NMEA 4_10 system id to its own constellation`() {
        fuser.accept(gga("120000.00", sats = "00"))
        for (sys in listOf(1, 2, 3, 4, 5, 6, 9)) fuser.accept("\$GNGSA,A,3,05,,,,,,,,,,,,1.5,0.9,1.2,$sys")
        fuser.accept(gga("120001.00", sats = "00"))
        // GP5, GL5, GA5, GB5, GQ5, GI5 and an unknown system kept under GN: seven distinct satellites.
        assertEquals(7, fixes.last().satsUsed)
    }

    @Test
    fun `BeiDou BD and QZSS QZ talkers fold onto GB and GQ`() {
        fuser.accept(gga("120000.00", sats = "00"))
        fuser.accept("\$BDGSA,A,3,07,,,,,,,,,,,,1.5,0.9,1.2")
        fuser.accept("\$GBGSV,1,1,01,07,45,120,40")
        assertEquals("GB", gsv.last().constellation)
        assertTrue(gsv.last().entries.single().usedInFix)
        fuser.accept("\$QZGSV,1,1,01,02,30,60,35")
        assertEquals("GQ", gsv.last().constellation)
        assertFalse(gsv.last().entries.single().usedInFix)
        assertEquals(mapOf("GB" to 1, "GQ" to 1), fuser.timingStats.gsvCountByTalker)
        assertEquals(mapOf("BD" to 1), fuser.timingStats.gsaCountByTalker)
    }

    @Test
    fun `GN GSA marks a satellite used in any constellation GSV`() {
        fuser.accept(gga("120000.00", sats = "00"))
        fuser.accept("\$GNGSA,A,3,12,,,,,,,,,,,,1.5,0.9,1.2")   // no system id: kept under GN
        fuser.accept("\$GPGSV,1,1,01,12,50,100,42")
        assertTrue(gsv.last().entries.single().usedInFix)
    }

    @Test
    fun `Galileo prefers E1 signal 7 over E5a signal 1 and fills blanks from the other signal`() {
        fuser.accept("\$GAGSV,1,1,01,11,30,200,38,1")
        fuser.accept("\$GAGSV,1,1,01,11,,,45,7")
        val e = gsv.last().entries.single()
        assertEquals(11, e.svid)
        assertEquals(45.0, e.snrDbHz!!, 0.0)
        assertEquals(30, e.elevationDeg)
        assertEquals(200, e.azimuthDeg)
        assertEquals("GA", gsv.last().constellation)
    }

    @Test
    fun `Galileo E1-A signal 6 ranks after E1-BC and before other signals`() {
        fuser.accept("\$GAGSV,1,1,01,11,30,200,30,5")
        fuser.accept("\$GAGSV,1,1,01,11,30,200,33,6")
        assertEquals(33.0, gsv.last().entries.single().snrDbHz!!, 0.0)
        fuser.accept("\$GAGSV,1,1,01,11,30,200,36,7")
        assertEquals(36.0, gsv.last().entries.single().snrDbHz!!, 0.0)
    }

    @Test
    fun `BeiDou prefers B1I signal 1 over B1C signal 3`() {
        fuser.accept("\$GBGSV,1,1,01,21,40,90,41,1")
        fuser.accept("\$GBGSV,1,1,01,21,40,90,47,3")
        assertEquals(41.0, gsv.last().entries.single().snrDbHz!!, 0.0)
    }

    @Test
    fun `GPS prefers L1 and orders unlisted signals by id`() {
        fuser.accept("\$GPGSV,1,1,01,03,40,90,30,8")
        fuser.accept("\$GPGSV,1,1,01,03,40,90,35,5")
        assertEquals(35.0, gsv.last().entries.single().snrDbHz!!, 0.0)
        fuser.accept("\$GPGSV,1,1,01,03,40,90,44,1")
        assertEquals(44.0, gsv.last().entries.single().snrDbHz!!, 0.0)
    }

    @Test
    fun `several signals count distinct satellites, a stale signal is dropped`() {
        fuser.accept("\$GPGSV,1,1,02,03,40,90,30,1,04,20,180,25")
        fuser.accept("\$GPGSV,1,1,02,03,40,90,33,8,05,10,270,20")   // 3 distinct: 03, 04, 05
        fuser.accept(gga("120000.00", sats = "00"))
        assertEquals(3, fixes.last().satsVisible)
        // 11 s later only signal 8 is refreshed: signal 1 is stale and dropped -> trust its own total (2).
        now += 11_000
        fuser.accept("\$GPGSV,1,1,02,03,40,90,33,8,05,10,270,20")
        fuser.accept(gga("120011.00", sats = "00"))
        assertEquals(2, fixes.last().satsVisible)
    }

    @Test
    fun `multi-message GSV sequence is emitted once complete and restarted by message 1`() {
        fuser.accept("\$GPGSV,2,1,05,01,10,10,10,02,20,20,20,03,30,30,30,04,40,40,40")
        assertTrue(gsv.isEmpty())
        fuser.accept("\$GPGSV,2,1,05,01,10,10,11,02,20,20,21,03,30,30,31,04,40,40,41")   // restart
        fuser.accept("\$GPGSV,2,2,05,05,50,50,51")
        assertEquals(listOf(1, 2, 3, 4, 5), gsv.single().entries.map { it.svid })
        assertEquals(11.0, gsv.single().entries.first().snrDbHz!!, 0.0)
    }

    @Test
    fun `GSV without satellites is labelled UNKNOWN`() {
        fuser.accept("\$GPGSV,1,1,00")
        assertEquals("UNKNOWN", gsv.single().constellation)
        assertTrue(gsv.single().entries.isEmpty())
    }

    @Test
    fun `MediaTek ACCURACY is used when there is no GST, and expires`() {
        fuser.accept("\$GNACCURACY,10.5,0.0,0.2,12.4")
        fuser.accept(gga("120000.00", quality = 1))
        assertEquals(10.5, fixes.last().hAccM!!, 0.0)
        assertEquals(12.4, fixes.last().vAccM!!, 0.0)
        assertEquals(NmeaFuser.AccuracySource.RECEIVER_PROPRIETARY, fuser.timingStats.lastAccuracySource)
        now += 3_000   // beyond the 2.5 s enrichment window
        fuser.accept(gga("120003.00", quality = 1))
        assertNull(fixes.last().hAccM)
        assertEquals(NmeaFuser.AccuracySource.DOP_ESTIMATE, fuser.timingStats.lastAccuracySource)
        fuser.accept(gga("120004.00", quality = 1, hdop = ""))
        assertEquals(NmeaFuser.AccuracySource.UNKNOWN, fuser.timingStats.lastAccuracySource)
    }

    @Test
    fun `GST error-ellipse axes take precedence over lat-lon sigmas`() {
        fuser.accept("\$GNGST,120000.00,0.5,0.030,0.020,45.0,0.025,0.022,0.040")
        fuser.accept(gga("120000.00"))
        val expected = 1.515 * sqrt((0.030 * 0.030 + 0.020 * 0.020) / 2.0)
        assertEquals(expected, fixes.last().hAccM!!, 1e-4)
        assertEquals(0.040, fixes.last().vAccM!!, 0.0)
        assertEquals(0.022, fixes.last().stdDevEastM!!, 0.0)
        assertEquals(0.025, fixes.last().stdDevNorthM!!, 0.0)
        assertEquals(NmeaFuser.AccuracySource.RECEIVER_GST, fuser.timingStats.lastAccuracySource)
    }

    @Test
    fun `GST without horizontal sigmas leaves accuracy unknown`() {
        fuser.accept("\$GNGST,120000.00,0.5,,,,,,0.040")
        fuser.accept(gga("120000.00"))
        assertNull(fixes.last().hAccM)
        assertEquals(0.040, fixes.last().vAccM!!, 0.0)
        assertEquals(NmeaFuser.AccuracySource.DOP_ESTIMATE, fuser.timingStats.lastAccuracySource)
    }

    @Test
    fun `held GGA is released by the next epoch RMC`() {
        // The releasing RMC is stored after the release, so the date comes from the earlier RMC.
        fuser.accept("\$GNRMC,120000.00,A,4807.038,N,01131.000,E,0.0,0.0,150326,,,R")
        fuser.accept("\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020")
        fuser.accept(gga("120000.00"))
        assertEquals(1, fixes.size)
        fuser.accept(gga("120001.00"))          // GST expected at this time: held
        assertEquals(1, fixes.size)
        fuser.accept("\$GNRMC,120002.00,A,4807.038,N,01131.000,E,0.0,0.0,150326,,,R")
        assertEquals(2, fixes.size)
        assertEquals(Instant.parse("2026-03-15T12:00:01Z"), fixes.last().timeUtc)
    }

    @Test
    fun `held GGA is released by the next epoch ZDA and by a GGA without time`() {
        fuser.accept("\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020")
        fuser.accept(gga("120000.00"))
        fuser.accept(gga("120001.00"))
        assertEquals(1, fixes.size)
        fuser.accept("\$GNZDA,120002.00,15,03,2026,00,00")
        assertEquals(2, fixes.size)
        fuser.accept(gga("120003.00"))          // held again
        assertEquals(2, fixes.size)
        fuser.accept(gga(""))                   // no time: releases the held fix (and is emitted itself)
        assertTrue(fixes.size >= 3)
        assertEquals(Instant.parse("2026-03-15T12:00:03Z"), fixes[2].timeUtc)
    }

    @Test
    fun `held GGA is not released by sentences without time`() {
        fuser.accept("\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020")
        fuser.accept(gga("120000.00"))
        fuser.accept(gga("120001.00"))
        fuser.accept("\$GPGSA,A,3,01,02,03,,,,,,,,,,1.5,0.9,1.2")
        fuser.accept("\$GPGSV,1,1,01,01,40,90,30")
        assertEquals(1, fixes.size)
        fuser.flushIfStale(now + 301)
        assertEquals(2, fixes.size)
    }

    @Test
    fun `ZDA whose time disagrees with GGA is ignored, the RMC date is used`() {
        fuser.accept("\$GNRMC,120000.00,A,4807.038,N,01131.000,E,0.0,0.0,150326,,,R")
        fuser.accept(gga("120000.00"))
        fuser.accept("\$GNZDA,083000.00,20,07,2026,00,00")   // 3.5 h away from the GGA time
        fuser.accept(gga("120001.00"))
        assertEquals(TimestampSource.GNSS_PROVIDER, fixes.last().timestampSource)
        assertEquals(Instant.parse("2026-03-15T12:00:01Z"), fixes.last().timeUtc)
        // A ZDA without a usable date is ignored too.
        fuser.accept("\$GNZDA,120002.00,,,,00,00")
        fuser.accept(gga("120002.00"))
        assertEquals(TimestampSource.GNSS_PROVIDER, fixes.last().timestampSource)
        assertEquals(2, fuser.timingStats.zdaCount)
    }

    @Test
    fun `GGA without time takes the ZDA epoch, then the RMC epoch, then the device clock`() {
        fuser.accept("\$GNZDA,120000.50,15,03,2026,00,00")
        fuser.accept(gga(""))
        assertEquals(TimestampSource.NMEA_ZDA, fixes.last().timestampSource)
        assertEquals(Instant.parse("2026-03-15T12:00:00.500Z"), fixes.last().timeUtc)

        fuser.reset()
        fuser.accept("\$GNRMC,120000.00,A,4807.038,N,01131.000,E,0.0,0.0,150326,,,R")
        fuser.accept(gga(""))
        assertEquals(TimestampSource.GNSS_PROVIDER, fixes.last().timestampSource)
        assertEquals(Instant.parse("2026-03-15T12:00:00Z"), fixes.last().timeUtc)

        fuser.reset()
        fuser.accept(gga(""))
        assertEquals(TimestampSource.DEVICE, fixes.last().timestampSource)
        assertEquals(now, fixes.last().timeUtc.toEpochMilli())
    }

    @Test
    fun `GGA after UTC midnight is dated the next day from a pre-midnight RMC`() {
        fuser.accept("\$GNRMC,235959.80,A,4807.038,N,01131.000,E,0.0,0.0,311225,,,R")
        fuser.accept(gga("000000.00"))
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), fixes.last().timeUtc)
    }

    @Test
    fun `GGA without geoid separation has no ellipsoidal height`() {
        fuser.accept(gga("120000.00", geoid = ""))
        assertNull(fixes.last().altEllipsoidalM)
        assertEquals(545.4, fixes.last().altMslM!!, 0.0)
        assertEquals(RtkStatus.FIX, fixes.last().rtkStatus)
    }

    @Test
    fun `RMC speed is converted from knots and stale GSA DOP is not attached`() {
        fuser.accept("\$GPGSA,A,3,01,02,03,04,,,,,,,,,1.5,0.9,1.2")
        fuser.accept("\$GNRMC,120000.00,A,4807.038,N,01131.000,E,10.0,90.0,150326,,,R")
        fuser.accept(gga("120000.00"))
        assertEquals(10.0 * 1852.0 / 3600.0, fixes.last().speedMps!!, 1e-3)
        assertEquals(90.0, fixes.last().courseDeg!!, 0.0)
        assertEquals(1.5, fixes.last().pDop!!, 0.0)
        now += 6_000
        fuser.accept(gga("120006.00"))
        assertNull(fixes.last().pDop)
        assertNull(fixes.last().speedMps)   // RMC 6 s old is outside the 2.5 s window
    }

    @Test
    fun `reset clears counters and the last-fix summary`() {
        fuser.accept("\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020")
        fuser.accept(gga("120000.00"))
        fuser.accept("\$GPGSA,A,3,01,02,03,04,,,,,,,,,1.5,0.9,1.2")
        fuser.accept("\$GPGSV,1,1,01,01,40,90,30")
        fuser.reset()
        val s = fuser.timingStats
        assertEquals(0, s.ggaCount + s.gstCount + s.emittedFixCount)
        assertNull(s.lastRtkStatus)
        assertNull(s.lastHAccM)
        assertTrue(s.gsaCountByTalker.isEmpty() && s.gsvCountByTalker.isEmpty())
        assertEquals(NmeaFuser.AccuracySource.UNKNOWN, s.lastAccuracySource)
    }

    private class TraceRecorder : GnssLogger {
        val lines = mutableListOf<String>()
        override val enabled: Boolean = true
        override fun d(tag: String, message: String) { lines += "D $message" }
        override fun i(tag: String, message: String) {}
        override fun w(tag: String, message: String, throwable: Throwable?) {}
        override fun e(tag: String, message: String, throwable: Throwable?) {}
        override fun diagnostic(tag: String, message: String, level: DiagnosticLevel, throwable: Throwable?) {}
        override fun isDue(key: String, intervalMs: Long): Boolean = true
        override fun trace(area: String, message: String) { lines += message }
    }

    @Test
    fun `debug trace explains dropped and overridden inputs`() {
        val log = TraceRecorder().also { GnssLog.install(it) }
        fuser.accept("\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020")
        fuser.accept("\$GNRMC,120000.00,A,4807.038,N,01131.000,E,0.0,0.0,150326,,,R")
        fuser.accept("\$GPGSA,A,3,01,02,03,04,05,06,07,08,09,10,11,12,1.5,0.9,1.2")
        fuser.accept("\$GPGSV,1,1,03,01,40,90,30,02,40,90,30,03,40,90,30")
        fuser.accept(gga("120000.00", sats = "05"))
        assertTrue(log.lines.toString(), log.lines.any { it.contains("fix t=120000.00") && it.contains("accSource=GST") })
        assertTrue(log.lines.any { it.contains("sats disagree") })
        assertTrue(log.lines.any { it.contains("GSV from an older epoch") })

        now += 6_000
        fuser.accept("\$GNACCURACY,10.5,0.0,0.2,12.4")
        fuser.accept(gga("120006.00", geoid = ""))
        assertTrue(log.lines.any { it.contains("ACCURACY (age") })
        assertTrue(log.lines.any { it.contains("GST t=120000.00 not attached") })
        assertTrue(log.lines.any { it.contains("RMC t=120000.00 not attached") })
        assertTrue(log.lines.any { it.contains("DOP not attached") })
        assertTrue(log.lines.any { it.contains("no geoid separation") })

        now += 6_000
        fuser.accept(gga("120012.00"))
        assertTrue(log.lines.any { it.contains("none (GST stale, ACCURACY stale)") })

        fuser.accept(gga("120013.00", quality = 0))
        assertTrue(log.lines.any { it.contains("quality 0") })
        fuser.accept("\$GNZDA,083000.00,20,07,2026,00,00")
        assertTrue(log.lines.any { it.contains("ZDA ignored") })
    }

    @Test
    fun `debug trace reports absent enrichments`() {
        val log = TraceRecorder().also { GnssLog.install(it) }
        fuser.accept(gga("120000.00"))
        assertTrue(log.lines.toString(), log.lines.any { it.contains("none (GST absent, ACCURACY absent)") })
    }
}
