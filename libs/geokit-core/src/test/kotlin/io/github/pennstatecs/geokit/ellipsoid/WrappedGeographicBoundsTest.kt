package io.github.pennstatecs.geokit.ellipsoid

import org.junit.Assert.*
import org.junit.Test

class WrappedGeographicBoundsTest {
    @Test fun crossesDatelineOnShortArc() {
        val b=WrappedGeographicBounds.fromPoints(listOf(10.0 to 179.0,12.0 to -179.0))!!
        assertTrue(b.crossesAntimeridian)
        assertEquals(2.0,b.widthDeg,0.0)
        assertEquals(-180.0,b.centerLonDeg,0.0)
        assertTrue(b.contains(11.0,180.0))
        assertTrue(b.contains(11.0,-180.0))
        assertFalse(b.contains(11.0,0.0))
        assertFalse(b.contains(13.0,179.5))
    }
    @Test fun ordinaryAndDegenerateExtents() {
        val b=WrappedGeographicBounds.fromPoints(listOf(40.0 to -76.0,42.0 to -74.0))!!
        assertFalse(b.crossesAntimeridian)
        assertEquals(-75.0,b.centerLonDeg,0.0)
        assertEquals(2.0,b.widthDeg,0.0)
        val single=WrappedGeographicBounds.fromPoints(listOf(0.0 to 180.0,1.0 to -180.0))!!
        assertEquals(0.0,single.widthDeg,0.0)
        assertTrue(single.contains(.5,180.0))
        assertFalse(single.contains(.5,179.0))
        assertNull(WrappedGeographicBounds.fromPoints(emptyList()))
    }
    @Test fun tiesAreDeterministicAndAllPointsContained() {
        val p=listOf(0.0 to -180.0,1.0 to -90.0,2.0 to 0.0,3.0 to 90.0)
        val b=WrappedGeographicBounds.fromPoints(p)!!
        assertEquals(b,WrappedGeographicBounds.fromPoints(p.reversed()))
        assertEquals(270.0,b.widthDeg,0.0)
        assertTrue(p.all { b.contains(it.first,it.second) })
    }
    @Test fun invalidInputsRejected() {
        assertTrue(runCatching { WrappedGeographicBounds.fromPoints(listOf(91.0 to 0.0)) }.isFailure)
        assertTrue(runCatching { WrappedGeographicBounds.fromPoints(listOf(0.0 to Double.NaN)) }.isFailure)
        assertTrue(runCatching { WrappedGeographicBounds.fromPoints(listOf(0.0 to 181.0)) }.isFailure)
    }
}
