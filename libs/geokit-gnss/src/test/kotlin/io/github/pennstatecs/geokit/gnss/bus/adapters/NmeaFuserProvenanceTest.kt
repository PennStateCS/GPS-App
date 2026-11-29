package io.github.pennstatecs.geokit.gnss.bus.adapters

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression (2026-11-29): a fused fix's provenance names the ORIGINAL GGA observation — its arrival time and the
 * connection generation that delivered it — even when the GGA was held for its GST and released later by another
 * sentence, the hold timer, or end of stream. Previously the TCP source stamped both at publication.
 */
class NmeaFuserProvenanceTest {
    private val fixes = mutableListOf<Fix>()
    private var wall = 1_000_000L
    private val registry = NmeaRegistry(mapOf("GGA" to GgaParser(), "RMC" to RmcParser(), "GST" to GstParser(), "ZDA" to ZdaParser()), verifyChecksum = false)
    private val fuser = NmeaFuser(Provider.EXTERNAL_TCP, registry, onFix = { fixes.add(it) }, onGsv = {}, clock = { wall })

    private fun gga(t: String) = "\$GNGGA,$t,4118.4448800,N,07601.2345600,W,4,18,0.6,180.0,M,-33.0,M,1.0,0000"
    private fun gst(t: String) = "\$GNGST,$t,0.020,,,,0.010,0.010,0.020"

    /** Establishes the GST cadence so the next GGA is held. */
    private fun warmUp() {
        fuser.accept(gga("120000.00"), 10, 1); fuser.accept(gst("120000.00"), 11, 1)
        fuser.accept(gga("120001.00"), 1_010, 1); wall += 50; fuser.accept(gst("120001.00"), 1_011, 1)
        fixes.clear()
    }

    @Test fun `GGA released by its GST keeps its own arrival and generation`() {
        warmUp()
        wall += 950
        fuser.accept(gga("120002.00"), 2_000, 1)           // held for GST
        assertEquals(0, fixes.size)
        wall += 120
        fuser.accept(gst("120002.00"), 2_120, 2)           // a different (newer) line context releases it
        val p = fixes.single().provenance!!
        assertEquals(2_000L, p.arrivalMonotonicMs)
        assertEquals(1L, p.connectionGeneration)
    }

    @Test fun `GGA released by the next epoch, the hold timer or flush keeps its own provenance`() {
        warmUp()
        wall += 950
        fuser.accept(gga("120002.00"), 2_000, 7)
        wall += 900
        fuser.accept("\$GNRMC,120003.00,A,4118.4448800,N,07601.2345600,W,0.01,0.0,201126,,,R", 2_900, 8)   // next epoch
        assertEquals(2_000L, fixes.single().provenance!!.arrivalMonotonicMs)
        assertEquals(7L, fixes.single().provenance!!.connectionGeneration)
        fixes.clear()
        fuser.accept(gga("120003.00"), 3_000, 7)
        wall += 400; fuser.flushIfStale()                 // hold cap (300 ms) expired
        assertEquals(3_000L, fixes.single().provenance!!.arrivalMonotonicMs)
        fixes.clear()
        wall += 600
        fuser.accept(gga("120004.00"), 4_000, 7)
        fuser.flush()                                     // end of stream
        assertEquals(4_000L, fixes.single().provenance!!.arrivalMonotonicMs)
    }

    @Test fun `reset drops the pending observation and its provenance`() {
        warmUp()
        wall += 950
        fuser.accept(gga("120002.00"), 2_000, 1)
        fuser.reset()
        fuser.flush()
        assertEquals(0, fixes.size)
    }

    /**
     * Updated 2026-11-29. The fuser now always attaches a provenance object, because it can always
     * state which measurements the sentence supplied, so the old "no provenance in, none out"
     * assertion no longer holds and the behaviour change is intended. What must still be absent is
     * the LINK metadata this file is about: the fuser does not invent an arrival time or a
     * connection generation it was never given. Measurement-origin stamping and the
     * nothing-is-fabricated rules are covered by NmeaFuserMeasurementProvenanceTest.
     */
    @Test fun `lines without link metadata keep arrival and generation unknown`() {
        fuser.accept(gga("120000.00"))
        val p = fixes.single().provenance
        assertNotNull("provenance is now always attached", p)
        assertNull(p!!.arrivalMonotonicMs)
        assertNull(p.connectionGeneration)
    }
}
