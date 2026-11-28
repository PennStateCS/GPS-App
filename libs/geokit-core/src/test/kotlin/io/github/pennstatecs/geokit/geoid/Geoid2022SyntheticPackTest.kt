package io.github.pennstatecs.geokit.geoid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [Geoid2022Model] on synthetic SRGP v2 packs ([SrgpTestPacks]) with known node values.
 *
 * Independent references: Catmull-Rom bicubic interpolation has linear precision (weights sum to 1 and
 * reproduce t), and the edge padding is linear extrapolation, so a field that is exactly linear in the
 * global node indices must be reproduced exactly (to rounding) anywhere, including tile seams, tile
 * edges stored only in the neighbour and the 180 deg meridian. The time-dependent value is checked
 * against the NGS formula N(t) = S + V (mjd - 58849) / 365.25 with independently known MJDs.
 */
class Geoid2022SyntheticPackTest {

    // American Samoa "AS" grid: 60 nodes/degree, 1 deg tiles.
    private val asNpd = 60

    /** N in mm = 20000 + 7 k + 3 m (k, m: global node indices from -90 / -180). */
    private val linear = { k: Int, m: Int -> 20_000 + 7 * k + 3 * m }

    private fun expectedLinearM(lat: Double, lonEastOfMinus180: Double): Double =
        (20_000 + 7 * (lat + 90.0) * asNpd + 3 * lonEastOfMinus180 * asNpd) / 1000.0

    private fun asTile(row: Int, col: Int, f: (Int, Int) -> Int = linear) = SrgpTestPacks.tile(row, col, asNpd, 1, f)

    private fun asPack(tiles: List<SrgpTestPacks.Tile>, region: String = "AS", quantity: String = "geoidHeight",
                       units: Int = 1000, npd: Int = asNpd, version: Int = 2, model: String = "GEOID2022") =
        GeoidTilePack.fromBytes(
            SrgpTestPacks.pack(version = version, nodesPerDegree = npd, model = model, region = region,
                quantity = quantity, units = units, tiles = tiles),
        )

    /** Global rate grid "GL": 4 nodes/degree, 5 deg tiles, micrometres per year. */
    private fun glPack(tiles: List<SrgpTestPacks.Tile>) = GeoidTilePack.fromBytes(
        SrgpTestPacks.pack(nodesPerDegree = 4, tileDegrees = 5, region = "GL", quantity = "geoidVelocity",
            units = 1_000_000, tiles = tiles),
    )

    private fun GeoidResult.value(): Double = (this as? GeoidResult.Value)?.undulationM ?: error("no value: $this")
    private fun GeoidResult.reason(): GeoidUnavailableReason = (this as? GeoidResult.Unavailable)?.reason ?: error("value: $this")

    // Point inside tile (row 75, col 9) = lat -15..-14, lon -171..-170; the 4x4 window stays inside it.
    private val lat = -14.4321
    private val lon = -170.6543

    @Test
    fun `linear field is reproduced exactly inside a tile`() {
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(75, 9)))) }
        assertEquals(expectedLinearM(lat, lon + 180.0), m.undulation(lat, lon).value(), 1e-9)
        assertEquals(GeoidAvailability.PARTIAL, m.availability)
    }

    @Test
    fun `linear field is reproduced across a tile corner using four tiles`() {
        val tiles = listOf(asTile(75, 9), asTile(75, 10), asTile(76, 9), asTile(76, 10))
        val m = Geoid2022Model { listOf(asPack(tiles)) }
        for ((la, lo) in listOf(-14.0003 to -170.0004, -13.9991 to -169.9987, -14.0 to -170.0, -14.0 to -170.37)) {
            assertEquals("$la,$lo", expectedLinearM(la, lo + 180.0), m.undulation(la, lo).value(), 1e-9)
        }
    }

    @Test
    fun `node on a tile row edge is read from the southern neighbour when the northern tile is absent`() {
        // lat -14.0 is the north edge of row 75 and the south edge of the absent row 76.
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(75, 9)))) }
        assertEquals(expectedLinearM(-14.0, 9.5), m.undulation(-14.0, -170.5).value(), 1e-9)
    }

    @Test
    fun `node on the 180 meridian is read from the tile west of it`() {
        // lon -180 is column 0 at its west edge; only column 359 (179..180 E) is present.
        // In that tile the 180 meridian is global node index m = 360 * 60.
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(75, 359)))) }
        assertEquals(expectedLinearM(-14.5, 360.0), m.undulation(-14.5, -180.0).value(), 1e-9)
        assertEquals(expectedLinearM(-14.5, 360.0), m.undulation(-14.5, 180.0).value(), 1e-9)
    }

    @Test
    fun `window reaching a missing neighbour tile is TILE_NOT_AVAILABLE`() {
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(75, 9)))) }
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, m.undulation(-14.0005, -170.5).reason())
        // Covered by the AS grid but no AS tiles at all in another region list: NA point without NA packs.
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, m.undulation(40.0, -77.0).reason())
    }

    @Test
    fun `official grid edge pads by linear extrapolation`() {
        // AS grid south edge is -22 deg: tile row 68 holds it. Linear padding keeps the field linear.
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(68, 9)))) }
        assertEquals(expectedLinearM(-21.9993, 9.5), m.undulation(-21.9993, -170.5).value(), 1e-9)
        assertEquals(expectedLinearM(-22.0, 9.5), m.undulation(-22.0, -170.5).value(), 1e-9)
    }

    @Test
    fun `corrupt static tile is LOAD_FAILED with the tile message`() {
        val bad = SrgpTestPacks.Tile(75, 9, ByteArray(40) { 0x7F })
        val m = Geoid2022Model { listOf(asPack(listOf(bad))) }
        val r = m.undulation(lat, lon) as GeoidResult.Unavailable
        assertEquals(GeoidUnavailableReason.LOAD_FAILED, r.reason)
        assertTrue(r.detail, r.detail.contains("unreadable"))
    }

    @Test
    fun `velocity and time-dependent undulation follow the NGS formula`() {
        // Constant rate -1.5 mm/yr = -1500 micrometres/yr; tile (row 15, col 1) = lat -15..-10, lon -175..-170.
        val gl = glPack(listOf(SrgpTestPacks.tile(15, 1, 4, 5) { _, _ -> -1500 }))
        val m = Geoid2022Model { listOf(asPack(listOf(asTile(75, 9))), gl) }
        val v = m.velocity(lat, lon) as Geoid2022VelocityResult.Value
        assertEquals(-0.0015, v.metresPerYear, 1e-15)
        val s = m.undulation(lat, lon).value()
        // MJD 2025-01-01 = 60676, 2020-01-01 = 58849 (reference epoch -> no change).
        assertEquals(60676, Geoid2022Model.modifiedJulianDay(2025, 1, 1))
        assertEquals(s, m.undulationAt(lat, lon, 2020, 1, 1).value(), 0.0)
        assertEquals(s - 0.0015 * (60676 - 58849) / 365.25, m.undulationAt(lat, lon, 2025, 1, 1).value(), 1e-12)
    }

    @Test
    fun `velocity grid wraps across 0 degrees longitude instead of extrapolating`() {
        // Field depends on latitude only; nodes at lon 0 need the column west of 0 (tile col 35).
        val f = { k: Int, _: Int -> 100 + 5 * k }
        val gl = glPack(listOf(SrgpTestPacks.tile(20, 35, 4, 5, f), SrgpTestPacks.tile(20, 36, 4, 5, f)))
        val m = Geoid2022Model { listOf(gl) }
        val r = m.velocity(12.3, 0.1) as Geoid2022VelocityResult.Value
        assertEquals((100 + 5 * (12.3 + 90.0) * 4) / 1e6, r.metresPerYear, 1e-15)
        // Only the east tile: the wrapped window column is missing.
        val east = Geoid2022Model { listOf(glPack(listOf(SrgpTestPacks.tile(20, 36, 4, 5, f)))) }
        assertTrue(east.velocity(12.3, 0.1) is Geoid2022VelocityResult.Unavailable)
    }

    @Test
    fun `velocity failures are reported, never substituted`() {
        val asOnly = Geoid2022Model { listOf(asPack(listOf(asTile(75, 9)))) }
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, (asOnly.velocity(lat, lon) as Geoid2022VelocityResult.Unavailable).reason)
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, asOnly.undulationAt(lat, lon, 2025, 1, 1).reason())

        val glMissing = Geoid2022Model { listOf(glPack(listOf(SrgpTestPacks.tile(0, 0, 4, 5) { _, _ -> 1 }))) }
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, (glMissing.velocity(lat, lon) as Geoid2022VelocityResult.Unavailable).reason)

        val glCorrupt = Geoid2022Model { listOf(glPack(listOf(SrgpTestPacks.Tile(15, 1, ByteArray(30) { 0x7F })))) }
        assertEquals(GeoidUnavailableReason.LOAD_FAILED, (glCorrupt.velocity(lat, lon) as Geoid2022VelocityResult.Unavailable).reason)

        val failing = Geoid2022Model { throw IllegalStateException("gone") }
        assertEquals(GeoidUnavailableReason.LOAD_FAILED, (failing.velocity(lat, lon) as Geoid2022VelocityResult.Unavailable).reason)
        // Diagnostics on a model that failed to load are empty and do not throw.
        assertEquals(GeoidTileCacheStats(0, 0, 0, 0, 0), failing.cacheStats())
        failing.clearCache()
    }

    @Test
    fun `packs that are not GEOID2022 v2 of a known grid are rejected as LOAD_FAILED`() {
        val t = listOf(asTile(75, 9))
        val bad = listOf(
            "v1" to { asPack(t, version = 1) },
            "unknown region" to { asPack(t, region = "XX") },
            "quantity mismatch" to { asPack(t, quantity = "geoidVelocity") },
            "units mismatch" to { asPack(t, units = 1_000_000) },
            "nodes mismatch" to { asPack(listOf(SrgpTestPacks.tile(75, 9, 30, 1, linear)), npd = 30) },
        )
        for ((name, make) in bad) {
            val m = Geoid2022Model { listOf(make()) }
            val r = m.undulation(lat, lon) as GeoidResult.Unavailable
            assertEquals(name, GeoidUnavailableReason.LOAD_FAILED, r.reason)
        }
    }

    @Test
    fun `MJD rejects years outside 1 to 9999`() {
        assertThrows(IllegalArgumentException::class.java) { Geoid2022Model.modifiedJulianDay(0, 1, 1) }
        assertThrows(IllegalArgumentException::class.java) { Geoid2022Model.modifiedJulianDay(10000, 1, 1) }
        // Published reference: MJD 0 = 1858-11-17, 51544 = 2000-01-01.
        assertEquals(0, Geoid2022Model.modifiedJulianDay(1858, 11, 17))
        assertEquals(51544, Geoid2022Model.modifiedJulianDay(2000, 1, 1))
    }
}
