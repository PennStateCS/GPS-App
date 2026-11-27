package io.github.pennstatecs.geokit.gnss.satellites

import io.github.pennstatecs.geokit.gnss.bus.adapters.GsvEntry
import io.github.pennstatecs.geokit.gnss.bus.adapters.GsvMessage
import io.github.pennstatecs.geokit.gnss.log.DiagnosticLevel
import io.github.pennstatecs.geokit.gnss.log.GnssLog
import io.github.pennstatecs.geokit.gnss.log.GnssLogger
import io.github.pennstatecs.geokit.gnss.model.Constellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Constellation naming, SNR half-life smoothing (after exactly one half-life the old value keeps weight
 * 0.5, an independent property of exp(-ln2 dt / T)), eviction and the debug summary of [SatelliteInventory].
 */
class SatelliteInventoryBranchTest {

    private var t = 100.0
    private val inv = SatelliteInventory(halfLifeSeconds = 10.0, evictionSeconds = 30.0, nowSeconds = { t }, debugName = "test")

    @After fun tearDown() = GnssLog.uninstall()

    private fun msg(c: String, vararg e: GsvEntry) = GsvMessage(c, e.toList())
    private fun sat(svid: Int, snr: Double? = 40.0, el: Int? = 30, az: Int? = 120, used: Boolean = false) =
        GsvEntry(svid, el, az, snr, used)

    @Test
    fun `every constellation label maps to its system`() {
        val expected = mapOf(
            "GPS" to Constellation.GPS, "gp" to Constellation.GPS, "GN" to Constellation.GPS,
            "GLO" to Constellation.GLONASS, "GLONASS" to Constellation.GLONASS, "GL" to Constellation.GLONASS,
            "GAL" to Constellation.GALILEO, "Galileo" to Constellation.GALILEO, "GA" to Constellation.GALILEO,
            "BDS" to Constellation.BEIDOU, "BEIDOU" to Constellation.BEIDOU, "GB" to Constellation.BEIDOU, "BD" to Constellation.BEIDOU,
            "QZSS" to Constellation.QZSS, "GQ" to Constellation.QZSS,
            "SBAS" to Constellation.SBAS,
            "IRNSS" to Constellation.IRNSS, "NAVIC" to Constellation.IRNSS, "GI" to Constellation.IRNSS,
            "UNKNOWN" to Constellation.UNKNOWN, "XX" to Constellation.UNKNOWN,
        )
        for ((label, c) in expected) {
            inv.reset()
            val s = inv.consume(msg(label, sat(1)))
            assertEquals(label, c, s.satellites.single().constellation)
        }
    }

    @Test
    fun `SNR smoothing keeps half the old value after one half-life`() {
        inv.consume(msg("GP", sat(5, snr = 40.0)))
        t += 10.0
        val s = inv.consume(msg("GP", sat(5, snr = 20.0)))
        assertEquals(30.0, s.satellites.single().cn0DbHz!!, 1e-12)
    }

    @Test
    fun `a satellite without SNR keeps its geometry but loses the old SNR`() {
        inv.consume(msg("GP", sat(5, snr = 40.0)))
        val s = inv.consume(msg("GP", sat(5, snr = null, el = null, az = null)))
        val only = s.satellites.single()
        assertNull(only.cn0DbHz)
        assertNull(only.elevationDeg)
        assertNull(only.azimuthDeg)
    }

    @Test
    fun `other constellations are evicted after the eviction time`() {
        inv.consume(msg("GL", sat(70)))
        t += 31.0
        val s = inv.consume(msg("GP", sat(5)))
        assertEquals(listOf(Constellation.GPS), s.satellites.map { it.constellation })
    }

    @Test
    fun `empty message prunes nothing and epoch carries fractional seconds`() {
        t = 100.25
        inv.consume(msg("GP", sat(5), sat(6, used = true)))
        val s = inv.consume(msg("GP"))
        assertEquals(2, s.satellites.size)
        assertEquals(1, s.satellites.count { it.usedInFix == true })
        assertEquals(100L, s.epoch.epochSecond)
        assertEquals(250_000_000, s.epoch.nano)
    }

    private class Trace : GnssLogger {
        val lines = mutableListOf<String>()
        override val enabled = true
        override fun d(tag: String, message: String) { lines += message }
        override fun i(tag: String, message: String) {}
        override fun w(tag: String, message: String, throwable: Throwable?) {}
        override fun e(tag: String, message: String, throwable: Throwable?) {}
        override fun diagnostic(tag: String, message: String, level: DiagnosticLevel, throwable: Throwable?) {}
        override fun isDue(key: String, intervalMs: Long) = true
        override fun trace(area: String, message: String) { lines += message }
    }

    @Test
    fun `debug summary and eviction are traced when tracing is on`() {
        val log = Trace().also { GnssLog.install(it) }
        inv.consume(msg("GL", sat(70, snr = null, el = null)))
        t += 6.0
        inv.consume(msg("GP", sat(5)))
        assertTrue(log.lines.toString(), log.lines.any { it.contains("test visible=2") && it.contains("withGeom=1") && it.contains("1 held from >5 s ago") })
        t += 31.0
        inv.consume(msg("GP", sat(5)))
        assertTrue(log.lines.any { it.contains("evicted 1 satellite") })
        inv.reset()
        assertTrue(log.lines.any { it.contains("Reset") })
    }
}
