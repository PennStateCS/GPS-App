package io.github.pennstatecs.geokit.validation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatLonValidationTest {

    @Test fun `isValidLatLon gate`() {
        assertTrue(LatLonValidation.isValidLatLon(41.0, -75.0))
        assertFalse(LatLonValidation.isValidLatLon(0.0, 0.0))
        assertFalse(LatLonValidation.isValidLatLon(Double.NaN, 1.0))
        assertFalse(LatLonValidation.isValidLatLon(1.0, Double.POSITIVE_INFINITY))
        assertFalse(LatLonValidation.isValidLatLon(91.0, 0.0))
        assertFalse(LatLonValidation.isValidLatLon(0.0, 181.0))
    }

    @Test fun `bounds are inclusive and only the 0,0 point is null island`() {
        assertTrue(LatLonValidation.isValidLatLon(90.0, 180.0))
        assertTrue(LatLonValidation.isValidLatLon(-90.0, -180.0))
        assertTrue("on the equator, away from 0,0", LatLonValidation.isValidLatLon(0.0, 10.0))
        assertTrue("on the prime meridian, away from 0,0", LatLonValidation.isValidLatLon(51.5, 0.0))
        assertFalse(LatLonValidation.isValidLatLon(5e-8, -5e-8))
        assertTrue(LatLonValidation.isValidLatLon(2e-7, 0.0))
    }

    @Test fun `the per-field parts compose to the whole-position gate`() {
        val values = listOf(Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, -181.0, -180.0, -90.5,
            -90.0, -1e-7, -5e-8, 0.0, -0.0, 5e-8, 1e-7, 2e-7, 41.0, 90.0, 90.5, 180.0, 181.0)
        for (lat in values) for (lon in values) {
            val legacyGate = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0 &&
                !(kotlin.math.abs(lat) < LatLonValidation.NULL_ISLAND_EPSILON_DEG &&
                    kotlin.math.abs(lon) < LatLonValidation.NULL_ISLAND_EPSILON_DEG)
            assertTrue("$lat $lon", legacyGate == LatLonValidation.isValidLatLon(lat, lon))
            assertTrue("$lat $lon", LatLonValidation.isValidLatLon(lat, lon) == (LatLonValidation.isValidLatitude(lat) &&
                LatLonValidation.isValidLongitude(lon) && !LatLonValidation.isNullIsland(lat, lon)))
        }
        assertFalse(LatLonValidation.isNullIsland(Double.NaN, 0.0))
        assertTrue(LatLonValidation.isNullIsland(-0.0, 5e-8))
        assertFalse(LatLonValidation.isValidLatitude(90.0000001))
        assertTrue(LatLonValidation.isValidLongitude(-180.0))
    }
}
