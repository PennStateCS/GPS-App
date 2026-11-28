package io.github.pennstatecs.geokit.geoid

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * SRGP pack reading and validation against packs built by [SrgpTestPacks] (the documented byte layout).
 * Decoding is checked as an encode/decode identity; malformed headers and tiles must be rejected with
 * the documented exception types, never read as data.
 */
class GeoidTilePackValidationTest {

    private val npd = 4
    private val deg = 5
    private fun gl(row: Int, col: Int, f: (Int, Int) -> Int = { k, m -> 1000 + k - m }) =
        SrgpTestPacks.tile(row, col, npd, deg, f)

    private fun glPack(tiles: List<SrgpTestPacks.Tile>, version: Int = 1, model: String = "EGM96", units: Int = 1000,
                       countOverride: Int? = null,
                       indexOverride: ((List<SrgpTestPacks.IndexEntry>) -> List<SrgpTestPacks.IndexEntry>)? = null) =
        SrgpTestPacks.pack(version = version, nodesPerDegree = npd, tileDegrees = deg, model = model, region = "GL",
            quantity = "geoidHeight", units = units, tiles = tiles, countOverride = countOverride, indexOverride = indexOverride)

    @Test
    fun `grid spec rejects out-of-range nodes per degree and tile sizes that do not divide 180`() {
        GeoidGridSpec(GeoidModelId.EGM96, 1, 90)
        GeoidGridSpec(GeoidModelId.EGM96, 120, 1)
        assertThrows(IllegalArgumentException::class.java) { GeoidGridSpec(GeoidModelId.EGM96, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { GeoidGridSpec(GeoidModelId.EGM96, 121, 1) }
        assertThrows(IllegalArgumentException::class.java) { GeoidGridSpec(GeoidModelId.EGM96, 4, 0) }
        assertThrows(IllegalArgumentException::class.java) { GeoidGridSpec(GeoidModelId.EGM96, 4, 7) }
        assertThrows(IllegalArgumentException::class.java) { GeoidGridSpec(GeoidModelId.EGM96, 4, 180) }
    }

    @Test
    fun `grid spec tile geometry and tileOf at the poles and the antimeridian`() {
        val s = GeoidGridSpec(GeoidModelId.EGM2008, npd, deg)
        assertEquals(21, s.tileSize)
        assertEquals(36, s.tileRows)
        assertEquals(72, s.tileCols)
        assertEquals(GeoidTileKey(35, 0), s.tileOf(90.0, -180.0))
        assertEquals(GeoidTileKey(0, 0), s.tileOf(-90.0, 180.0))   // +180 is the same meridian as -180
        assertEquals(GeoidTileKey(18, 36), s.tileOf(0.0, 0.0))
        assertEquals(GeoidTileKey(17, 71), s.tileOf(-0.1, 179.9))
        assertEquals(GeoidTileKey(17, 71), s.tileOf(-0.1, -180.1))  // wraps
    }

    @Test
    fun `v1 pack decodes exactly what was encoded`() {
        val f = { k: Int, m: Int -> 50_000 - 37 * k + 11 * m + (k * m) % 5 }
        val pack = GeoidTilePack.fromBytes(glPack(listOf(gl(20, 35, f), gl(20, 36, f))))
        assertEquals(1, pack.formatVersion)
        assertEquals("", pack.gridRegion)
        assertEquals("geoidHeight", pack.quantity)
        assertEquals(1000, pack.unitsPerValue)
        assertEquals("synthetic.bin", pack.sourceFile)
        assertEquals(2, pack.tileCount)
        assertEquals(setOf(GeoidTileKey(20, 35), GeoidTileKey(20, 36)), pack.keys)
        val v = pack.loadTile(GeoidTileKey(20, 36))!!
        val s = pack.spec.tileSize
        val expected = IntArray(s * s) { idx -> f(20 * 20 + idx / s, 36 * 20 + idx % s) }
        assertArrayEquals(expected, v)
        assertFalse(pack.contains(GeoidTileKey(0, 0)))
        assertNull(pack.loadTile(GeoidTileKey(0, 0)))
        pack.close()   // no-op for an in-memory pack
        assertEquals(2, pack.tileCount)
    }

    @Test
    fun `digest is checked case-insensitively and a mismatch is rejected`() {
        val bytes = glPack(listOf(gl(0, 0)))
        val sha = GeoidTilePack.sha256Hex(bytes)
        assertEquals(1, GeoidTilePack.fromBytes(bytes, sha.uppercase()).tileCount)
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(bytes, "f".repeat(64)) }
    }

    @Test
    fun `malformed headers are rejected`() {
        val t = listOf(gl(0, 0))
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(glPack(t, version = 0)) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(glPack(t, model = "EGM84")) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(glPack(t, version = 2, units = 1_000_001)) }
        assertThrows(IllegalArgumentException::class.java) {
            GeoidTilePack.fromBytes(SrgpTestPacks.pack(nodesPerDegree = npd, tileDegrees = deg, region = "", tiles = t))
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoidTilePack.fromBytes(SrgpTestPacks.pack(nodesPerDegree = npd, tileDegrees = deg, quantity = "", tiles = t))
        }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(glPack(t, countOverride = -1)) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(glPack(t, countOverride = 36 * 72 + 1)) }
        // Spec errors inside the header (nodes/degree 0) surface as IllegalArgumentException too.
        assertThrows(IllegalArgumentException::class.java) {
            GeoidTilePack.fromBytes(SrgpTestPacks.pack(version = 1, nodesPerDegree = 0, tileDegrees = deg, model = "EGM96", tiles = emptyList()))
        }
    }

    @Test
    fun `malformed index entries are rejected`() {
        val t = listOf(gl(0, 0))
        fun with(edit: (SrgpTestPacks.IndexEntry) -> SrgpTestPacks.IndexEntry) =
            glPack(t, indexOverride = { idx -> idx.map(edit) })
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(row = 36) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(row = -1) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(col = 72) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(col = -1) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(length = 0) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(length = (1 shl 22) + 1) }) }
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(with { it.copy(length = it.length + 1) }) }
        val two = listOf(gl(0, 0), gl(0, 1))
        val dup = glPack(two, indexOverride = { idx -> idx.map { it.copy(row = 0, col = 0) } })
        assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromBytes(dup) }
    }

    @Test
    fun `implausible stored values are rejected on load for v1 and v2`() {
        val huge = { _: Int, _: Int -> 200_001 }
        val v1 = GeoidTilePack.fromBytes(glPack(listOf(gl(0, 0, huge))))
        val e1 = assertThrows(IllegalStateException::class.java) { v1.loadTile(GeoidTileKey(0, 0)) }
        assertTrue(e1.message!!, e1.message!!.contains("implausible N"))
        val v2 = GeoidTilePack.fromBytes(glPack(listOf(gl(0, 0, huge)), version = 2, model = "GEOID2022"))
        val e2 = assertThrows(IllegalStateException::class.java) { v2.loadTile(GeoidTileKey(0, 0)) }
        assertTrue(e2.message!!, e2.message!!.contains("implausible geoidHeight"))
        // The limit is inclusive: exactly 200 m still loads.
        val edge = GeoidTilePack.fromBytes(glPack(listOf(gl(0, 0) { _, _ -> -200_000 })))
        assertEquals(-200_000, edge.loadTile(GeoidTileKey(0, 0))!![0])
    }

    @Test
    fun `short, over-long, dictionary and corrupt tile streams fail as IllegalStateException`() {
        val s = npd * deg + 1
        val raw = SrgpTestPacks.rawTile(IntArray(s * s) { 1234 }, s)
        val short = SrgpTestPacks.Tile(0, 0, SrgpTestPacks.deflate(raw.copyOf(raw.size - 2)))
        val long = SrgpTestPacks.Tile(0, 1, SrgpTestPacks.deflate(raw + byteArrayOf(0, 0)))
        val dict = SrgpTestPacks.Tile(0, 2, SrgpTestPacks.deflate(raw, dictionary = byteArrayOf(1, 2, 3, 4)))
        val good = SrgpTestPacks.deflate(raw)
        val corrupt = SrgpTestPacks.Tile(0, 3, good.copyOf().also { for (i in 2 until it.size) it[i] = 0xFF.toByte() })
        val pack = GeoidTilePack.fromBytes(glPack(listOf(short, long, dict, corrupt)))
        for (c in 0..3) {
            val e = assertThrows("col $c", IllegalStateException::class.java) { pack.loadTile(GeoidTileKey(0, c)) }
            assertTrue(e.message!!, e.message!!.contains("geoid tile"))
        }
    }

    @Test
    fun `composite source picks the first holder and counts the union`() {
        val a = GeoidTilePack.fromBytes(glPack(listOf(gl(1, 1) { _, _ -> 1 }, gl(1, 2) { _, _ -> 1 })))
        val b = GeoidTilePack.fromBytes(glPack(listOf(gl(1, 2) { _, _ -> 2 }, gl(1, 3) { _, _ -> 2 })))
        val c = CompositeGeoidTileSource(listOf(a, b))
        assertEquals(3, c.tileCount)
        assertEquals(a.spec, c.spec)
        assertEquals(1, c.loadTile(GeoidTileKey(1, 2))!![0])
        assertEquals(2, c.loadTile(GeoidTileKey(1, 3))!![0])
        assertNull(c.loadTile(GeoidTileKey(5, 5)))
        assertFalse(c.contains(GeoidTileKey(5, 5)))
        assertThrows(IllegalArgumentException::class.java) { CompositeGeoidTileSource(emptyList()) }
    }

    @Test
    fun `file packs open lazily, a bad file is closed and rejected, manifests reject unsafe names`() {
        val dir = Files.createTempDirectory("srgp").toFile()
        try {
            val bytes = glPack(listOf(gl(3, 4)))
            val good = java.io.File(dir, "good.srgp").also { it.writeBytes(bytes) }
            val sha = GeoidTilePack.sha256Hex(bytes)
            GeoidTilePack.fromFile(good, sha).use { p ->
                assertEquals(1, p.tileCount)
                assertEquals(1000 + 3 * 20 - 4 * 20, p.loadTile(GeoidTileKey(3, 4))!![0])
            }
            val badBytes = "JUNK".toByteArray() + bytes
            val bad = java.io.File(dir, "bad.srgp").also { it.writeBytes(badBytes) }
            assertThrows(IllegalArgumentException::class.java) { GeoidTilePack.fromFile(bad, GeoidTilePack.sha256Hex(badBytes)) }
            // The rejected file handle was released: the file can be deleted (matters on Windows).
            assertTrue(bad.delete())

            // sha256sum binary-mode marker "*" is accepted.
            assertEquals(1, GeoidTilePack.fromManifest(dir, "$sha *good.srgp").single().also { it.close() }.tileCount)
            for (name in listOf(".", "..", "c:good.srgp", "sub\\good.srgp")) {
                assertThrows(name, IllegalArgumentException::class.java) { GeoidTilePack.fromManifest(dir, "$sha  $name") }
            }
            assertTrue(GeoidTilePack.fromManifest(dir, "\n# only comments\n\n").isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
