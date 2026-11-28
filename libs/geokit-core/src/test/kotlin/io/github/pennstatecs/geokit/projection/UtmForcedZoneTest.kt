package io.github.pennstatecs.geokit.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * UTM in a caller-chosen zone (staying in one zone near an edge) and argument validation.
 * References: PROJ 9.8.1 / pyproj 3.8.0, `Transformer.from_crs(4326, 326zz or 327zz, always_xy=True)`,
 * computed once for this test (not GeoKit output).
 */
class UtmForcedZoneTest {

    private data class Ref(val zone: Int, val lat: Double, val lon: Double, val e: Double, val n: Double)

    private val refs = listOf(
        Ref(17, 40.7128, -74.0060, 1090971.0418, 4530466.2748),   // New York, one zone west (about 7 deg off CM)
        Ref(19, 40.7128, -74.0060, 77084.6972, 4518943.3985),     // New York, one zone east
        Ref(56, -33.8688, 151.2093, 334368.6336, 6250948.3454),   // Sydney, own zone, south
    )

    @Test
    fun `forced-zone forward matches PROJ to a millimetre`() {
        for (r in refs) {
            val p = Utm.forward(r.lat, r.lon, r.zone)
            assertEquals(r.zone, p.zone)
            assertEquals("zone ${r.zone} E", r.e, p.eastingM, 1e-3)
            assertEquals("zone ${r.zone} N", r.n, p.northingM, 1e-3)
        }
    }

    @Test
    fun `forced-zone inverse recovers the input`() {
        for (r in refs) {
            val h = if (r.lat >= 0) 'N' else 'S'
            val (lat, lon) = Utm.inverse(r.e, r.n, r.zone, h)
            assertEquals(r.lat, lat, 1e-8)
            assertEquals(r.lon, lon, 1e-8)
        }
    }

    @Test
    fun `invalid zones, hemispheres and coordinates are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(40.0, -74.0, 0) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(40.0, -74.0, 61) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(90.1, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(-90.1, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(0.0, 180.1) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(0.0, -180.1) }
        assertThrows(IllegalArgumentException::class.java) { Utm.forward(Double.NaN, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Utm.inverse(500000.0, 0.0, 0, 'N') }
        assertThrows(IllegalArgumentException::class.java) { Utm.inverse(500000.0, 0.0, 61, 'N') }
        assertThrows(IllegalArgumentException::class.java) { Utm.inverse(500000.0, 0.0, 18, 'X') }
        assertThrows(IllegalArgumentException::class.java) { Utm.projection(0, 'N') }
        assertThrows(IllegalArgumentException::class.java) { Utm.projection(18, 's') }
        assertEquals(Utm.projection(18, 'S'), Utm.projection(18, 'S'))
    }
}
