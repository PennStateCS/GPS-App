package io.github.pennstatecs.geokit.crs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Input validation and edge cases of [CrsRegistry]: invalid positions, UTM limits and hemisphere
 * (EPSG 326zz / 327zz, zone = floor((lon + 180) / 6) + 1), search ranking, catalog files that try to
 * reuse built-in ids, and a missing/broken SPCS2022 boundary resource.
 */
class CrsRegistryEdgeCaseTest {

    private val registry = CrsRegistry()

    private val h = CrsCatalogCsv.HEADER_V2
    private val tm = "tm,lat_0=0;lon_0=-77;k_0=0.9996;x_0=500000;y_0=0"
    private fun fixture(vararg lines: String) = { CrsCatalogCsv.parse((listOf(h) + lines).joinToString("\n"), CrsCatalogId.SPCS2022) }

    @Test
    fun `utm rejects zones outside 1-60 and unknown hemispheres`() {
        assertThrows(IllegalArgumentException::class.java) { registry.utm(0, 'N') }
        assertThrows(IllegalArgumentException::class.java) { registry.utm(61, 'N') }
        assertThrows(IllegalArgumentException::class.java) { registry.utm(18, 'n') }
        assertThrows(IllegalArgumentException::class.java) { registry.utm(18, 'X') }
        assertEquals(32618, registry.utm(18, 'N').epsg)
        assertEquals(32718, registry.utm(18, 'S').epsg)
        assertEquals(32760, registry.utm(60, 'S').epsg)
    }

    @Test
    fun `atPosition rejects non-finite and out-of-range positions for every catalog`() {
        val bad = listOf(Double.NaN to 0.0, 0.0 to Double.NaN, Double.POSITIVE_INFINITY to 0.0, 0.0 to Double.NEGATIVE_INFINITY,
            90.0001 to 0.0, -90.0001 to 0.0, 0.0 to 180.0001, 0.0 to -180.0001)
        for (c in CrsCatalogId.entries) for ((lat, lon) in bad) {
            assertTrue("$c $lat $lon", registry.atPosition(lat, lon, c).isEmpty())
        }
        for ((lat, lon) in bad) {
            val l = registry.locateSpcs2022(lat, lon)
            assertTrue(l.candidates.isEmpty())
            assertEquals(CrsLocationBasis.NONE, l.basis)
            assertFalse(l.nearBoundary)
        }
    }

    @Test
    fun `atPosition UTM follows the EPSG 80S to 84N limits and the hemisphere of the latitude`() {
        assertTrue(registry.atPosition(84.0001, 10.0, CrsCatalogId.UTM).isEmpty())
        assertTrue(registry.atPosition(-80.0001, 10.0, CrsCatalogId.UTM).isEmpty())
        assertEquals(32632, registry.atPosition(84.0, 10.0, CrsCatalogId.UTM).single().epsg)
        assertEquals(32732, registry.atPosition(-80.0, 10.0, CrsCatalogId.UTM).single().epsg)
        assertEquals(32631, registry.atPosition(0.0, 0.0, CrsCatalogId.UTM).single().epsg)   // equator is north
        assertEquals(32701, registry.atPosition(-0.0001, -180.0, CrsCatalogId.UTM).single().epsg)
        assertEquals(32660, registry.atPosition(1.0, 179.9999, CrsCatalogId.UTM).single().epsg)
    }

    @Test
    fun `atPosition SPCS83 returns nothing outside the US`() {
        assertTrue(registry.atPosition(48.85, 2.35, CrsCatalogId.SPCS83).isEmpty())
        assertTrue(registry.atPosition(40.0, -77.0, CrsCatalogId.SPCS83).isNotEmpty())
    }

    @Test
    fun `search ranks exact id, then name prefix, and clamps a negative limit`() {
        val exact = registry.search("EPSG:32618")
        assertEquals(32618, exact.first().epsg)
        val prefix = registry.search("Pennsylvania", catalog = CrsCatalogId.SPCS83)
        assertTrue(prefix.isNotEmpty())
        assertTrue(prefix.all { it.name.lowercase().contains("pennsylvania") })
        assertTrue(registry.search("utm", limit = -3).isEmpty())
        assertEquals(5, registry.search("", catalog = CrsCatalogId.UTM, limit = 5).size)
        assertTrue(registry.search("no such zone anywhere").isEmpty())
    }

    @Test
    fun `search ranks a name prefix before a substring match`() {
        val r = CrsRegistry(
            spcs2022Source = fixture(
                "S1,,Old Alpha,nad83-2011,$tm,metre,-80,39,-74,42,ds,test,verified_legacy,",
                "S2,,Alpha North,nad83-2011,$tm,metre,-80,39,-74,42,ds,test,verified_legacy,ALN",
            ),
            spcs2022BoundaryResource = null,
        )
        val hits = r.search("alpha", catalog = CrsCatalogId.SPCS2022)
        assertEquals(listOf("S2", "S1"), hits.map { it.zoneCode })
        // An alias equal to the query ranks as exact.
        assertEquals("S2", r.search("aln", catalog = CrsCatalogId.SPCS2022).first().zoneCode)
    }

    @Test
    fun `catalog entries reusing a built-in id are ignored with a problem`() {
        val r = CrsRegistry(
            spcs2022Source = fixture("C1,32618,Clash,nad83-2011,$tm,metre,-80,39,-74,42,ds,test,verified_legacy,"),
            spcs2022BoundaryResource = null,
        )
        val c = r.catalog(CrsCatalogId.SPCS2022)
        assertTrue(c.entries.isEmpty())
        assertTrue(c.problems.toString(), c.problems.any { it.contains("EPSG:32618") && it.contains("built-in") })
        // The built-in UTM zone still answers that id.
        val found = r.byEpsg(32618) as CrsLookup.Found
        assertEquals(CrsCatalogId.UTM, found.definition.catalog)
    }

    @Test
    fun `unknown SPCS2022 ids are unsupported, other unknown ids not found, bare codes are EPSG`() {
        val u = registry.byId("SPCS2022:999999")
        assertTrue(u is CrsLookup.Unsupported)
        assertNull((u as CrsLookup.Unsupported).definition)
        assertTrue(registry.byId("spcs83:1234") is CrsLookup.NotFound)
        assertTrue(registry.byId(" 32618 ") is CrsLookup.Found)
    }

    @Test
    fun `missing or unreadable boundary resource falls back to area-of-use envelopes`() {
        val line = "B1,,Box zone,nad83-2011,$tm,metre,-80,39,-74,42,ds,test,verified_legacy,"
        for (resource in listOf(null, "spcs/does_not_exist.bin")) {
            val r = CrsRegistry(spcs2022Source = fixture(line), spcs2022BoundaryResource = resource)
            val l = r.locateSpcs2022(40.0, -77.0)
            assertEquals(listOf("B1"), l.candidates.map { it.zoneCode })
            assertEquals(CrsLocationBasis.AREA_OF_USE_BOX, l.basis)
            assertFalse(l.nearBoundary)
            assertTrue(r.locateSpcs2022(10.0, -77.0).candidates.isEmpty())
            assertEquals(listOf("B1"), r.atPosition(40.0, -77.0, CrsCatalogId.SPCS2022).map { it.zoneCode })
        }
    }

    @Test
    fun `envelope fallback lists smaller boxes first`() {
        val r = CrsRegistry(
            spcs2022Source = fixture(
                "BIG,,Big,nad83-2011,$tm,metre,-90,30,-60,50,ds,test,verified_legacy,",
                "SMALL,,Small,nad83-2011,$tm,metre,-78,39,-76,41,ds,test,verified_legacy,",
            ),
            spcs2022BoundaryResource = null,
        )
        assertEquals(listOf("SMALL", "BIG"), r.locateSpcs2022(40.0, -77.0).candidates.map { it.zoneCode })
    }

    @Test
    fun `beta and non-operational SPCS2022 entries are opt-in in location`() {
        val r = CrsRegistry(
            spcs2022Source = fixture(
                "BETA,,Beta zone,nad83-2011,$tm,metre,-80,39,-74,42,ds,test,verified_beta,",
                "OFF,,Off zone,nad83-2011,$tm,metre,-80,39,-74,42,ds,,verified_legacy,",
            ),
            spcs2022BoundaryResource = null,
        )
        assertTrue(r.locateSpcs2022(40.0, -77.0).candidates.isEmpty())
        assertEquals(listOf("BETA"), r.locateSpcs2022(40.0, -77.0, includeBeta = true).candidates.map { it.zoneCode })
        assertEquals(setOf("BETA", "OFF"),
            r.locateSpcs2022(40.0, -77.0, includeNonOperational = true).candidates.map { it.zoneCode }.toSet())
        val off = r.byId("spcs2022:OFF") as CrsLookup.Unsupported
        assertTrue(off.explanation, off.explanation.contains("no verified test vectors"))
    }
}
