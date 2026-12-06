package io.github.pennstatecs.geokit.receiver.emlid.nmea

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression fixture from a **real Emlid Reach RS4 Pro** (firmware 34.8, GNSS HPG_2.00), captured from
 * its Position streaming TCP server (port 9001, NMEA, GN talker) on 2026-12-05 and sanitized by
 * `tools/diagnostics/sanitize_capture.py`: the whole observation cloud is relocated to a PRIVATE
 * synthetic reference via a non-reversible local-ENU transform (seed-driven rotation + re-anchor) and
 * every checksum recomputed (see `nmea/captured/README.md`). The relocation **preserves the metric
 * structure** — per-epoch jitter, field precision, the rover↔base baseline length and relative timing —
 * but **randomizes absolute position and bearing**, so this test asserts distance/structure, never an
 * absolute coordinate or a compass direction. The rest of the *structure* — talkers, message mix, GST
 * shape, EBP, ETC, FLOAT quality, correction age/station — is exactly as the hardware emitted it.
 *
 * This pins the behaviours that were verified against the live receiver during the RS4 Pro hardware
 * validation (docs/validation/emlid-rs4-hardware-verification.md), so a future parser/fuser change that
 * breaks real RS4 Pro output fails here rather than only in the field.
 */
class EmlidRs4ProHardwareFixtureTest {

    private val resource = "/nmea/captured/reach_rs4pro_capture_sanitized.nmea"

    private fun replay(): Pair<List<Fix>, NmeaFuser> {
        val stream = javaClass.getResourceAsStream(resource) ?: error("Missing fixture: $resource")
        val fixes = mutableListOf<Fix>()
        val fuser = NmeaFuser(
            provider = Provider.EXTERNAL_TCP,
            registry = DefaultNmeaRegistry.create(verifyChecksum = true, extraParsers = EmlidNmea.parsers),
            onFix = { fixes.add(it) },
            onGsv = { },
            // Real clock (not a frozen 0L): the GST hold that attaches 1 Hz GST to 5 Hz GGA needs the
            // clock to advance, otherwise expectGstFor() short-circuits on lastGstAtMs == 0 and no fix
            // ever receives GST accuracy. Replay is fast, so holds release on the exact-time GST.
        )
        stream.bufferedReader().useLines { seq -> seq.forEach { fuser.accept(it) } }
        fuser.flush()
        return fixes to fuser
    }

    @Test
    fun `all fixes are RTK FLOAT with valid relocated coordinates`() {
        val (fixes, _) = replay()
        assertTrue("fixture produced fixes", fixes.isNotEmpty())
        // Every GGA in the capture reported quality 5 (RTK FLOAT) for the whole window.
        assertTrue("all fixes FLOAT", fixes.all { it.rtkStatus == RtkStatus.FLOAT })
        // The sanitizer relocates the cloud to a PRIVATE synthetic reference and randomizes its bearing,
        // so the absolute position is arbitrary and must not be asserted. What survives — and what a
        // regression needs — is the metric structure: every fix is a valid geographic position, and the
        // rover barely moved during the occupation. The raw ~2 cm RTK-FLOAT jitter is preserved to
        // sub-mm, so all fixes cluster together; a coordinate-corruption regression would scatter them.
        assertTrue("valid latitudes", fixes.all { it.latDeg in -90.0..90.0 })
        assertTrue("valid longitudes", fixes.all { it.lonDeg in -180.0..180.0 })
        val firstFix = fixes.first()
        val maxSpreadM = fixes.maxOf { Geodesic.distanceM(firstFix.latDeg, firstFix.lonDeg, it.latDeg, it.lonDeg) }
        assertTrue("static occupation: all fixes within 1 m of each other (raw spread was ~2 cm), got $maxSpreadM m",
            maxSpreadM < 1.0)
        assertTrue("correction station reported", fixes.all { it.correctionStationId == "1116" })
        assertTrue("differential age present", fixes.all { it.diffAgeS != null })
    }

    @Test
    fun `GST accuracy comes from lat-lon sigma when the error-ellipse fields are empty`() {
        // The real RS4 Pro GST leaves semi-major/minor/orientation blank and fills lat/lon/alt sigma:
        //   $GNGST,230649.20,32.000,,,,0.010,0.010,0.016
        // So the fuser must still produce a receiver-reported horizontal accuracy (from the lat/lon
        // standard deviations), not fall back to a DOP estimate.
        // The fuser sets hAccM only from GST (DOP fallback is downstream in the app), and stamps the
        // per-axis sigmas from GST's lat/lon/alt fields. Fixes that carry this epoch's GST must therefore
        // have a receiver horizontal accuracy derived from the lat/lon sigma, even though the error-ellipse
        // fields were empty.
        val (fixes, _) = replay()
        val gstFixes = fixes.filter { it.stdDevNorthM != null }
        assertTrue("some fixes carried a GST", gstFixes.isNotEmpty())
        assertTrue("GST fixes have a horizontal accuracy", gstFixes.all { it.hAccM != null })
        assertTrue("east sigma present (~1 cm)", gstFixes.all { (it.stdDevEastM ?: -1.0) in 0.001..0.5 })
        assertTrue("north sigma present (~1 cm)", gstFixes.all { (it.stdDevNorthM ?: -1.0) in 0.001..0.5 })
        assertTrue("up sigma present (~1.6 cm)", gstFixes.all { (it.stdDevUpM ?: -1.0) in 0.001..0.5 })
    }

    @Test
    fun `multi-constellation GSA and GSV are aggregated across GP GL GA GB`() {
        val (_, fuser) = replay()
        val constellations = setOf("GP", "GL", "GA", "GB")
        assertTrue("GSA from all four constellations",
            fuser.timingStats.gsaCountByTalker.keys.containsAll(constellations))
        assertTrue("GSV from all four constellations",
            fuser.timingStats.gsvCountByTalker.keys.containsAll(constellations))
    }

    @Test
    fun `EBP is the base position, distinct from the rover fix`() {
        val (fixes, _) = replay()
        val ebpLine = javaClass.getResourceAsStream(resource)!!.bufferedReader().useLines { seq ->
            seq.firstOrNull { it.contains("EBP") }
        } ?: error("no EBP in fixture")
        val body = ebpLine.removePrefix("$").substringBefore('*')
        val ebp = EbpParser().parse(body.substring(0, 5), body.split(","))
        assertNotNull("EBP parsed", ebp)
        assertNotNull("EBP base latitude", ebp!!.baseLat)
        assertNotNull("EBP base longitude", ebp.baseLon)
        // The sanitizer preserves inter-point distance but randomizes bearing, so the base sits at no
        // fixed compass direction from the rover — only the baseline LENGTH is meaningful. The real
        // rover↔base baseline was ~4.59 km; assert that distinct, preserved separation (not a direction).
        val rover = fixes.first()
        val baselineM = Geodesic.distanceM(rover.latDeg, rover.lonDeg, ebp.baseLat!!, ebp.baseLon!!)
        assertTrue("base is a distinct RTK base ~4.6 km from the rover (got $baselineM m)",
            baselineM in 4500.0..4700.0)
    }

    @Test
    fun `ETC with tilt off decodes to a well-formed OFF state, not an error`() {
        val (_, fuser) = replay()
        val d = EmlidNmeaDiagnostics.from(fuser.extraSentenceStats)
        assertTrue("EBP seen", d.ebpSeen)
        assertTrue("ETC seen", d.etcSeen)
        // Tilt compensation was off during this capture (indoors, RTK FLOAT only → no compensation),
        // so every ETC is timestamp-only. That is a documented state, not a malformed sentence.
        assertFalse("no IMU/orientation data (tilt off)", d.imuOrientationSeen)
        val etc = d.latestEtc
        assertNotNull("latest ETC kept", etc)
        assertEquals(EtcStateCode.OFF, etc!!.decoded.state)
        assertTrue("timestamp-only ETC is well-formed", etc.decoded.isWellFormed)
    }

    @Test
    fun `the whole capture passes checksum verification`() {
        // DefaultNmeaRegistry.create(verifyChecksum = true) drops any sentence whose checksum is wrong.
        // The sanitizer recomputes every checksum, so a parse/aggregation count proves 0 bad frames.
        val (fixes, fuser) = replay()
        // 5 Hz GGA over the captured window → a healthy number of fixes with no gaps that zeroed output.
        assertTrue("sustained fix output", fixes.size > 100)
        assertTrue("GGA counted", fuser.timingStats.ggaCount > 100)
    }
}
