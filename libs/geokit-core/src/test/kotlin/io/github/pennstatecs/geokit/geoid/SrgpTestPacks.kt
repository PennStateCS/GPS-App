package io.github.pennstatecs.geokit.geoid

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.Deflater

/**
 * Test-only writer of small synthetic SRGP tile packs, following the byte layout documented in
 * [GeoidTilePack] and libs/geokit-core/tools/geoid/pack_geoid_tiles.py (v1) / pack_geoid2022.py (v2):
 * big-endian header ("SRGP", version, nodes/degree, tile degrees, UTF strings model / source file /
 * source SHA-256, v2 also grid region / quantity / units per value), tile count, an index of
 * (row, col, offset, length) and per-tile deflate streams of (base int, then one short delta per node
 * from the planar predictor left + below - below-left).
 *
 * Lets tests build packs with known node values (e.g. an exactly linear field) and with deliberately
 * malformed headers or tiles.
 */
internal object SrgpTestPacks {

    class Tile(val row: Int, val col: Int, val blob: ByteArray)

    /** Raw (uncompressed) tile payload: base value then the predictor deltas, row-major south to north. */
    fun rawTile(values: IntArray, size: Int): ByteArray {
        require(values.size == size * size)
        val out = ByteArrayOutputStream()
        val d = DataOutputStream(out)
        d.writeInt(values[0])
        for (i in 0 until size) for (j in 0 until size) {
            val pred = when {
                i == 0 && j == 0 -> values[0]
                i == 0 -> values[j - 1]
                j == 0 -> values[(i - 1) * size]
                else -> values[i * size + j - 1] + values[(i - 1) * size + j] - values[(i - 1) * size + j - 1]
            }
            val delta = values[i * size + j] - pred
            require(delta in Short.MIN_VALUE..Short.MAX_VALUE) { "delta $delta does not fit a short" }
            d.writeShort(delta)
        }
        d.flush()
        return out.toByteArray()
    }

    fun deflate(raw: ByteArray, dictionary: ByteArray? = null): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            if (dictionary != null) deflater.setDictionary(dictionary)
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Tile ([row], [col]) of a grid with [nodesPerDegree]/[tileDegrees], node value from global node indices. */
    fun tile(row: Int, col: Int, nodesPerDegree: Int, tileDegrees: Int, value: (k: Int, m: Int) -> Int): Tile {
        val per = nodesPerDegree * tileDegrees
        val s = per + 1
        val v = IntArray(s * s) { idx -> value(row * per + idx / s, col * per + idx % s) }
        return Tile(row, col, deflate(rawTile(v, s)))
    }

    data class IndexEntry(val row: Int, val col: Int, val offset: Long, val length: Int)

    fun pack(
        version: Int = 2,
        nodesPerDegree: Int = 60,
        tileDegrees: Int = 1,
        model: String = "GEOID2022",
        sourceFile: String = "synthetic.bin",
        sourceSha: String = "0".repeat(64),
        region: String = "AS",
        quantity: String = "geoidHeight",
        units: Int = 1000,
        tiles: List<Tile>,
        countOverride: Int? = null,
        indexOverride: ((List<IndexEntry>) -> List<IndexEntry>)? = null,
    ): ByteArray {
        val head = ByteArrayOutputStream()
        val h = DataOutputStream(head)
        fun utf(s: String) { val b = s.toByteArray(Charsets.UTF_8); h.writeShort(b.size); h.write(b) }
        h.write("SRGP".toByteArray(Charsets.US_ASCII))
        h.writeInt(version)
        h.writeInt(nodesPerDegree)
        h.writeInt(tileDegrees)
        utf(model)
        utf(sourceFile)
        utf(sourceSha)
        if (version == 2) {
            utf(region)
            utf(quantity)
            h.writeInt(units)
        }
        h.flush()
        val headerLen = head.size() + 4 + 12 * tiles.size
        var offset = headerLen.toLong()
        var index = tiles.map { t -> IndexEntry(t.row, t.col, offset, t.blob.size).also { offset += t.blob.size } }
        if (indexOverride != null) index = indexOverride(index)
        h.writeInt(countOverride ?: index.size)
        for (e in index) {
            h.writeShort(e.row); h.writeShort(e.col); h.writeInt(e.offset.toInt()); h.writeInt(e.length)
        }
        for (t in tiles) h.write(t.blob)
        h.flush()
        return head.toByteArray()
    }
}
