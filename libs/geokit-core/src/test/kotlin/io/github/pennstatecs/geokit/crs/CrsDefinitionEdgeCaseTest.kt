package io.github.pennstatecs.geokit.crs

import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Area-of-use geometry, labels and the documented failure modes of [CrsDefinition.forward]/[CrsDefinition.inverse]. */
class CrsDefinitionEdgeCaseTest {

    private val registry = CrsRegistry()

    @Test
    fun `area of use crossing the antimeridian contains both sides and edges`() {
        val a = AreaOfUse(west = 172.0, south = 51.0, east = -129.0, north = 72.0)
        assertTrue(a.contains(60.0, 175.0))
        assertTrue(a.contains(60.0, -150.0))
        assertTrue(a.contains(60.0, 180.0))
        assertTrue(a.contains(60.0, -180.0))
        assertTrue(a.contains(51.0, 172.0))
        assertTrue(a.contains(72.0, -129.0))
        assertFalse(a.contains(60.0, 0.0))
        assertFalse(a.contains(50.9, 175.0))
        assertFalse(a.contains(72.1, 175.0))
        assertFalse(a.contains(Double.NaN, 175.0))
        assertFalse(a.contains(60.0, Double.POSITIVE_INFINITY))
        assertTrue(AreaOfUse.WORLD.contains(-90.0, 180.0))
    }

    @Test
    fun `geographic definitions cannot project`() {
        val g = registry.geographic(ReferenceFrame.NAD83_2011)
        assertNull(g.projection)
        val e1 = assertThrows(IllegalStateException::class.java) { g.forward(40.0, -77.0) }
        assertTrue(e1.message!!, e1.message!!.contains("geographic"))
        val e2 = assertThrows(IllegalStateException::class.java) { g.inverse(0.0, 0.0) }
        assertTrue(e2.message!!, e2.message!!.contains("geographic"))
        assertEquals(g.name, g.label)
    }

    @Test
    fun `non-operational definitions say why they cannot project`() {
        val line = "N1,,No vectors,nad83-2011,tm,lat_0=0;lon_0=-77;k_0=0.9996;x_0=500000;y_0=0,metre,-80,39,-74,42,ds,,verified_legacy,"
        val d = CrsCatalogCsv.parse("${CrsCatalogCsv.HEADER_V2}\n$line", CrsCatalogId.SPCS2022).entries.single()
        assertFalse(d.operational)
        val e1 = assertThrows(IllegalStateException::class.java) { d.forward(40.0, -77.0) }
        assertTrue(e1.message!!, e1.message!!.contains("not operational"))
        val e2 = assertThrows(IllegalStateException::class.java) { d.inverse(0.0, 0.0) }
        assertTrue(e2.message!!, e2.message!!.contains("not operational"))
        assertEquals("No vectors (N1)", d.label)
        assertTrue(d.toString().contains("UNAVAILABLE"))
    }

    @Test
    fun `Hotine variant A zone projects forward but has no inverse`() {
        val homA = registry.catalog(CrsCatalogId.SPCS83).operational.first { it.method == ProjectionMethod.HOTINE_OBLIQUE_MERCATOR_A }
        val (e, n) = homA.forward(57.0, -133.0)
        assertTrue(e.isFinite() && n.isFinite())
        val ex = assertThrows(IllegalStateException::class.java) { homA.inverse(e, n) }
        assertTrue(ex.message!!, ex.message!!.contains("no inverse"))
        assertTrue(homA.label.endsWith("(${homA.zoneCode})"))
    }

    @Test
    fun `UTM labels are the plain name`() {
        val u = registry.utm(18, 'N')
        assertEquals(u.name, u.label)
    }

    @Test
    fun `definition needs a frame or a frame id`() {
        assertThrows(IllegalArgumentException::class.java) {
            CrsDefinition(
                id = "x:1", epsg = null, name = "x", zoneCode = null, catalog = CrsCatalogId.SPCS2022, kind = CrsKind.PROJECTED,
                frame = null, method = null, parameters = emptyMap(), unit = CrsUnit.METRE, areaOfUse = AreaOfUse.WORLD,
                dataset = "d", operational = false, statusNote = null,
            )
        }
    }

    @Test
    fun `zone location is ambiguous unless one clear polygon candidate`() {
        val d = registry.utm(18, 'N')
        assertFalse(CrsZoneLocation(listOf(d), CrsLocationBasis.ZONE_POLYGON, false).isAmbiguous)
        assertTrue(CrsZoneLocation(listOf(d), CrsLocationBasis.ZONE_POLYGON, true).isAmbiguous)
        assertTrue(CrsZoneLocation(listOf(d), CrsLocationBasis.AREA_OF_USE_BOX, false).isAmbiguous)
        assertTrue(CrsZoneLocation(listOf(d, d), CrsLocationBasis.ZONE_POLYGON, false).isAmbiguous)
        assertTrue(CrsZoneLocation(emptyList(), CrsLocationBasis.NONE, false).isAmbiguous)
    }
}
