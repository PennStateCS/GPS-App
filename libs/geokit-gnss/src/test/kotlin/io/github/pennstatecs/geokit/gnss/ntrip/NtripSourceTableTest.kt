package io.github.pennstatecs.geokit.gnss.ntrip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review 2026-11-28: real-world source-table variants. */
class NtripSourceTableTest {
    private fun str(lat: String, lon: String, misc: Boolean = true) =
        "STR;M;Id;RTCM 3.2;1005(10);2;GPS;NET;USA;$lat;$lon;1;0;Rx;none;B;N;9600" + (if (misc) ";misc" else "")

    @Test fun `18-field records without the misc field are accepted`() {
        val t = NtripSourceTableParser.parse(str("41.0", "-76.0", misc = false) + "\r\nENDSOURCETABLE")
        assertEquals(0, t.malformedRecords); assertEquals(9600, t.mountpoints.single().bitrateBps)
    }

    @Test fun `east longitudes 0-360 are normalised`() {
        val m = NtripSourceTableParser.parse(str("41.0", "284.0")).mountpoints.single()
        assertEquals(-76.0, m.longitudeDeg!!, 1e-12)
        assertEquals(180.0, NtripSourceTableParser.parse(str("0.5", "180.0")).mountpoints.single().longitudeDeg!!, 0.0)
    }

    @Test fun `the 0,0 placeholder is unknown, not the Gulf of Guinea`() {
        val m = NtripSourceTableParser.parse(str("0.00", "0.00")).mountpoints.single()
        assertNull(m.latitudeDeg); assertNull(m.longitudeDeg)
    }

    @Test fun `out-of-range values are still malformed and padded terminator is recognised`() {
        val t = NtripSourceTableParser.parse(str("91.0", "0.0") + "\r\n" + str("1.0", "361.0") + "\r\nCAS;x\r\nENDSOURCETABLE  \r\n")
        assertEquals(2, t.malformedRecords); assertEquals(1, t.otherRecords); assertTrue(t.terminated)
    }
}
