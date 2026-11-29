package io.github.pennstatecs.geokit.ellipsoid

import org.junit.Assert.*
import org.junit.Test

class GeographicBoundsTest {
    @Test fun ordinaryExtentsAndEmptyInput() {
        assertNull(GeographicBounds.fromPoints(emptyList()))
        val b = GeographicBounds.fromPoints(listOf(40.0 to -76.0,42.0 to -74.0,41.0 to -77.0))!!
        assertEquals(GeographicBounds(40.0,42.0,-77.0,-74.0),b)
        assertEquals(41.0,b.getCenterLat(),0.0)
        assertEquals(-75.5,b.getCenterLon(),0.0)
        assertEquals(3.0,b.getWidth(),0.0)
        assertEquals(2.0,b.getHeight(),0.0)
    }

    @Test fun preservesNonWrappingLegacySemantics() {
        val b=GeographicBounds.fromPoints(listOf(0.0 to 179.0,0.0 to -179.0))!!
        assertEquals(358.0,b.getWidth(),0.0)
        assertEquals(0.0,b.getCenterLon(),0.0)
    }
}
