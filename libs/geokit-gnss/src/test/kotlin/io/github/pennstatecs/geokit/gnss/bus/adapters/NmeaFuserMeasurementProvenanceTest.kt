package io.github.pennstatecs.geokit.gnss.bus.adapters

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Measurement-origin provenance stamped at the fuser boundary (intended behaviour, 2026-11-29).
 *
 * A fused fix always carries a non-null [io.github.pennstatecs.geokit.gnss.model.FixProvenance],
 * because the sentences themselves state which measurements they supplied. The contract these tests
 * pin is deliberately narrow:
 *
 *  - a measurement is tagged ONLY when the sentence actually supplied it (nothing is fabricated);
 *  - link metadata the caller did not supply stays null (it is not invented);
 *  - link metadata the caller DID supply is preserved verbatim;
 *  - datum, epoch and transformation are never filled in by the fuser, which does not know them.
 *
 * Accuracy from GST or proprietary receiver sentences is tagged NMEA. DOP-based estimates
 * are computed downstream, not inserted into the fused Fix. GGA with HDOP but no accuracy
 * sentence must leave both accuracy values and their origins absent.
 */
class NmeaFuserMeasurementProvenanceTest {
    private val fixes = mutableListOf<Fix>()
    private var wall = 1_000_000L
    private val registry = NmeaRegistry(
        mapOf("GGA" to GgaParser(), "RMC" to RmcParser(), "GST" to GstParser(), "ZDA" to ZdaParser()),
        verifyChecksum = false)
    private val fuser = NmeaFuser(Provider.EXTERNAL_TCP, registry,
        onFix = { fixes.add(it) }, onGsv = {}, clock = { wall })

    /** Full GGA: MSL height and geoid separation present, so an ellipsoidal height is derivable. */
    private fun ggaFull(t: String) =
        "\$GNGGA,$t,4118.4448800,N,07601.2345600,W,4,18,0.6,180.0,M,-33.0,M,1.0,0000"

    /** GGA with the geoid separation field empty: MSL is present, ellipsoidal height is NOT derivable. */
    private fun ggaNoGeoid(t: String) =
        "\$GNGGA,$t,4118.4448800,N,07601.2345600,W,4,18,0.6,180.0,M,,M,1.0,0000"

    /**
     * The invariant that matters: a height field is tagged exactly when the fix carries that value.
     * Asserted as a biconditional, so it fails both on a fabricated tag and on a dropped one.
     */
    private fun assertHeightTagsMatchValues(fix: Fix) {
        val m = requireNotNull(fix.provenance?.measurements) { "a fused fix must record measurement origins" }
        fun expected(value: Double?) = if (value != null) MeasurementOrigin.NMEA else null
        assertEquals("ellipsoidalHeight", expected(fix.altEllipsoidalM), m.ellipsoidalHeight)
        assertEquals("orthometricHeight", expected(fix.altMslM), m.orthometricHeight)
        assertEquals("geoidSeparation", expected(fix.geoidSeparationM), m.geoidSeparation)
    }

    @Test fun `absent link metadata still records measurement origins`() {
        fuser.accept(ggaFull("120000.00"))
        val fix = fixes.single()
        val p = requireNotNull(fix.provenance) { "a fused fix must carry provenance" }
        // Nothing was supplied about the link, so those stay unknown rather than being invented.
        assertNull(p.arrivalMonotonicMs)
        assertNull(p.connectionGeneration)
        // But the sentence did state where its heights came from, and that is recorded.
        assertEquals(MeasurementOrigin.NMEA, p.measurements?.ellipsoidalHeight)
        assertEquals(MeasurementOrigin.NMEA, p.measurements?.orthometricHeight)
        assertEquals(MeasurementOrigin.NMEA, p.measurements?.geoidSeparation)
        assertHeightTagsMatchValues(fix)
    }

    @Test fun `supplied arrival time and connection generation are preserved verbatim`() {
        fuser.accept(ggaFull("120001.00"), 4_242L, 7L)
        val p = fixes.single().provenance!!
        assertEquals(4_242L, p.arrivalMonotonicMs)
        assertEquals(7L, p.connectionGeneration)
        // Stamping origins must not displace the link metadata the caller gave us.
        assertEquals(MeasurementOrigin.NMEA, p.measurements?.orthometricHeight)
    }

    @Test fun `origins are stamped only for the fields the sentence supplies`() {
        fuser.accept(ggaNoGeoid("120002.00"))
        val fix = fixes.single()
        val m = fix.provenance!!.measurements!!
        // MSL was sent, so it is tagged.
        assertEquals(180.0, fix.altMslM!!, 1e-9)
        assertEquals(MeasurementOrigin.NMEA, m.orthometricHeight)
        // Geoid separation was absent, so neither it nor the height derived from it is claimed.
        assertNull(fix.geoidSeparationM)
        assertNull(m.geoidSeparation)
        assertNull(fix.altEllipsoidalM)
        assertNull(m.ellipsoidalHeight)
        assertHeightTagsMatchValues(fix)
    }

    @Test fun `no datum epoch or transformation is fabricated by the fuser`() {
        fuser.accept(ggaFull("120003.00"), 10L, 1L)
        val p = fixes.single().provenance!!
        // The fuser reads NMEA; it cannot know the reference frame, its epoch, or any applied
        // transformation. A non-null provenance must never be read as "the frame is known".
        assertNull("sourceDatum must not be assumed", p.sourceDatum)
        assertNull("outputDatum must not be assumed", p.outputDatum)
        assertNull("coordinateEpochYear must not be assumed", p.coordinateEpochYear)
        assertNull("transformation must not be invented", p.transformation)
    }

    @Test fun `GGA with DOP alone does not invent reported accuracy`() {
        fuser.accept(ggaFull("120004.00"))
        val fix=fixes.single()
        assertEquals(0.6,fix.hDop!!,1e-9)
        assertNull(fix.hAccM)
        assertNull(fix.vAccM)
        assertNull(fix.provenance!!.measurements!!.horizontalAccuracy)
        assertNull(fix.provenance!!.measurements!!.verticalAccuracy)
    }

    @Test fun `GST accuracy values carry NMEA origins`() {
        fuser.accept("\$GNGST,120005.00,0.1,0.03,0.02,45.0,0.02,0.03,0.04")
        fuser.accept(ggaFull("120005.00"))
        fuser.flush()
        val fix=fixes.single()
        org.junit.Assert.assertTrue(fix.hAccM!! > 0.0)
        assertEquals(0.04,fix.vAccM!!,1e-9)
        assertEquals(MeasurementOrigin.NMEA,fix.provenance!!.measurements!!.horizontalAccuracy)
        assertEquals(MeasurementOrigin.NMEA,fix.provenance!!.measurements!!.verticalAccuracy)
    }

}
