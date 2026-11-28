package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.gltf.Base64Decoder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Every rule of [GeoreferenceRules] as documented (ranges, null island, span limit, confidence bands,
 * including the LOW branch the detector keeps), plus Base64 padding states checked against
 * java.util.Base64 for valid input.
 */
class GeoreferenceRulesTest {

    private val small = PositionSpan(0.001, 0.001)

    @Test
    fun `reject explains each implausible position in rule order`() {
        assertEquals(GeoreferenceRules.Rejection.LONGITUDE_OUT_OF_RANGE, GeoreferenceRules.reject(180.1, 40.0, 100.0, small))
        assertEquals(GeoreferenceRules.Rejection.LONGITUDE_OUT_OF_RANGE, GeoreferenceRules.reject(-180.1, 40.0, 100.0, small))
        assertEquals(GeoreferenceRules.Rejection.LATITUDE_OUT_OF_RANGE, GeoreferenceRules.reject(-77.0, 90.1, 100.0, small))
        assertEquals(GeoreferenceRules.Rejection.LATITUDE_OUT_OF_RANGE, GeoreferenceRules.reject(-77.0, -90.1, 100.0, small))
        assertEquals(GeoreferenceRules.Rejection.HEIGHT_OUT_OF_RANGE, GeoreferenceRules.reject(-77.0, 40.0, 9000.1, small))
        assertEquals(GeoreferenceRules.Rejection.HEIGHT_OUT_OF_RANGE, GeoreferenceRules.reject(-77.0, 40.0, -1000.1, small))
        assertEquals(GeoreferenceRules.Rejection.NULL_ISLAND, GeoreferenceRules.reject(0.0, 0.0, 0.0, small))
        assertEquals(GeoreferenceRules.Rejection.SPAN_TOO_LARGE, GeoreferenceRules.reject(-77.0, 40.0, 100.0, PositionSpan(0.051, 0.0)))
        assertEquals(GeoreferenceRules.Rejection.SPAN_TOO_LARGE, GeoreferenceRules.reject(-77.0, 40.0, 100.0, PositionSpan(0.0, 0.051)))
        assertEquals(GeoreferenceRules.Rejection.NULL_ISLAND, GeoreferenceRules.reject(5e-7, -5e-7, 0.0, small))
    }

    @Test
    fun `plausible positions at the range limits are accepted`() {
        assertNull(GeoreferenceRules.reject(180.0, 90.0, 9000.0, PositionSpan(0.05, 0.05)))
        assertNull(GeoreferenceRules.reject(-180.0, -90.0, -1000.0, small))
        assertNull(GeoreferenceRules.reject(0.0, 1e-5, 0.0, small))   // on the equator but not at (0, 0)
        assertEquals(GeoreferenceRules.Rejection.LONGITUDE_OUT_OF_RANGE, GeoreferenceRules.reject(Double.NaN, 10.0, 10.0, small))
    }

    @Test
    fun `confidence bands with and without the LOW branch`() {
        assertEquals(GeoreferenceConfidence.HIGH, GeoreferenceRules.confidence(PositionSpan(1e-7, 0.005), withLowBranch = true))
        assertEquals(GeoreferenceConfidence.MEDIUM, GeoreferenceRules.confidence(PositionSpan(0.0, 0.001), withLowBranch = false))
        assertEquals(GeoreferenceConfidence.MEDIUM, GeoreferenceRules.confidence(PositionSpan(0.006, 0.001), withLowBranch = true))
        assertEquals(GeoreferenceConfidence.MEDIUM, GeoreferenceRules.confidence(PositionSpan(0.001, 0.049), withLowBranch = true))
        assertEquals(GeoreferenceConfidence.LOW, GeoreferenceRules.confidence(PositionSpan(0.05, 0.001), withLowBranch = true))
        assertEquals(GeoreferenceConfidence.LOW, GeoreferenceRules.confidence(PositionSpan(0.001, 0.06), withLowBranch = true))
        assertEquals(GeoreferenceConfidence.MEDIUM, GeoreferenceRules.confidence(PositionSpan(0.06, 0.06), withLowBranch = false))
        assertEquals("GLB_POSITION_WGS_LIKE", GeoreferenceRules.METHOD)
    }

    @Test
    fun `base64 padding states match java util Base64 for valid input`() {
        for (s in listOf("QQ==", "QUI=", "QUJD", "QQ", "QUI", "QQ= =", "QU I=", "")) {
            val canonical = s.replace(" ", "").let { if (it.length % 4 == 0) it else it + "=".repeat(4 - it.length % 4) }
            assertArrayEquals(s, java.util.Base64.getDecoder().decode(canonical), Base64Decoder.decode(s))
        }
    }

    @Test
    fun `base64 rejects padding in the wrong place, data after it and a lone character`() {
        for (s in listOf("=QUJ", "Q=UJ", "QQ=A", "QUI=A", "QQ==A", "Q", "QUJDQ", "QQ=")) {
            assertThrows(s, IllegalArgumentException::class.java) { Base64Decoder.decode(s) }
        }
    }
}
