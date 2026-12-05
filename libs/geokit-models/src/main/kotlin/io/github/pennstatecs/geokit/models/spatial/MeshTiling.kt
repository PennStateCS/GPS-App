package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh

import kotlin.math.floor

/** Integer plan cell (i along x/east, j along y/north). */
public data class TileKey(public val i: Int, public val j: Int)

public enum class TilingMode {
    /** Each triangle goes, whole, to the tile containing its plan centroid. Tile contents may overhang the cell. */
    BY_CENTROID,
    /** Triangles are cut at cell boundaries (exact, planar pieces); every piece lies inside its cell. */
    CLIP,
}

/**
 * One tile. [mesh] coordinates are RELATIVE TO [origin] (the cell centre at z = 0), so they stay tile-sized for
 * single-precision rendering even when the source is in projected or ECEF coordinates. [sourceTriangles] gives the
 * source triangle of each tile triangle.
 */
public class MeshTile internal constructor(
    public val key: TileKey,
    /** The cell in plan (z range from the content). */
    public val cell: MeshBox,
    public val origin: MeshPoint,
    public val mesh: TriangleMesh,
    sourceTriangles: IntArray,
) {
    private val src = sourceTriangles.copyOf()
    public fun sourceTriangles(): IntArray = src.copyOf()
}

/**
 * A regular plan grid of square cells of [tileSizeM], anchored at ([gridOriginX], [gridOriginY]); cell (i, j) covers
 * [x₀ + i·s, x₀ + (i + 1)·s) × [y₀ + j·s, y₀ + (j + 1)·s). Tiles are listed by (j, i); empty cells have no tile.
 *
 * CLIP mode computes each edge-boundary crossing from the edge's endpoints in a canonical order, so two triangles sharing
 * an edge produce bitwise-identical crossing points and are welded within a tile (exact-coordinate vertex weld). Across a
 * tile boundary the two sides agree to rounding (an edge spanning several cells is cut from different sub-segments), not
 * necessarily bit for bit. Total plan and 3D area are preserved up to rounding.
 */
public class MeshTiling internal constructor(
    public val tileSizeM: Double,
    public val gridOriginX: Double,
    public val gridOriginY: Double,
    public val mode: TilingMode,
    tiles: List<MeshTile>,
) {
    public val tiles: List<MeshTile> = java.util.Collections.unmodifiableList(ArrayList(tiles))
    private val byKey = tiles.associateBy { it.key }

    public fun keyFor(x: Double, y: Double): TileKey {
        require(x.isFinite() && y.isFinite())
        return TileKey(floor((x - gridOriginX) / tileSizeM).toInt(), floor((y - gridOriginY) / tileSizeM).toInt())
    }

    public fun tile(key: TileKey): MeshTile? = byKey[key]

    /** Non-empty tiles within [ring] cells (Chebyshev distance) of [key], including it, in (j, i) order. */
    public fun neighbourhood(key: TileKey, ring: Int = 1): List<MeshTile> {
        require(ring in 0..1024)
        val out = ArrayList<MeshTile>()
        for (j in key.j - ring..key.j + ring) for (i in key.i - ring..key.i + ring) byKey[TileKey(i, j)]?.let { out += it }
        return out
    }

    public companion object {
        public fun build(mesh: TriangleMesh, tileSizeM: Double, mode: TilingMode, gridOriginX: Double = 0.0, gridOriginY: Double = 0.0,
                         maxTiles: Int = 1_000_000, maxCellVisits: Long = 100_000_000L): MeshTiling {
            require(tileSizeM.isFinite() && tileSizeM > 0) { "Tile size must be positive" }
            require(gridOriginX.isFinite() && gridOriginY.isFinite() && maxTiles > 0 && maxCellVisits > 0)
            var visits = 0L
            val v = mesh.vertices(); val f = mesh.indices()
            fun cx(x: Double) = floor((x - gridOriginX) / tileSizeM)
            fun cy(y: Double) = floor((y - gridOriginY) / tileSizeM)
            val builders = HashMap<TileKey, TileBuilder>()
            fun builder(i: Int, j: Int): TileBuilder = builders.getOrPut(TileKey(i, j)) {
                require(builders.size < maxTiles) { "More than $maxTiles tiles" }
                TileBuilder(gridOriginX + (i + 0.5) * tileSizeM, gridOriginY + (j + 0.5) * tileSizeM)
            }
            val px = DoubleArray(24); val py = DoubleArray(24); val pz = DoubleArray(24)
            val qx = DoubleArray(24); val qy = DoubleArray(24); val qz = DoubleArray(24)
            for (t in 0 until f.size / 3) {
                val a = f[3 * t]; val b = f[3 * t + 1]; val c = f[3 * t + 2]
                if (mode == TilingMode.BY_CENTROID) {
                    val x = v[3 * a] / 3 + v[3 * b] / 3 + v[3 * c] / 3; val y = v[3 * a + 1] / 3 + v[3 * b + 1] / 3 + v[3 * c + 1] / 3
                    val tb = builder(checkedInt(cx(x)), checkedInt(cy(y)))
                    tb.triangle(t, v[3 * a], v[3 * a + 1], v[3 * a + 2], v[3 * b], v[3 * b + 1], v[3 * b + 2], v[3 * c], v[3 * c + 1], v[3 * c + 2])
                    continue
                }
                val lx = minOf(v[3 * a], v[3 * b], v[3 * c]); val hx = maxOf(v[3 * a], v[3 * b], v[3 * c])
                val ly = minOf(v[3 * a + 1], v[3 * b + 1], v[3 * c + 1]); val hy = maxOf(v[3 * a + 1], v[3 * b + 1], v[3 * c + 1])
                val i0 = checkedInt(cx(lx)); val i1 = checkedInt(cx(hx)); val j0 = checkedInt(cy(ly)); val j1 = checkedInt(cy(hy))
                // Every cell of the triangle's bounding box is clipped, even the empty ones of a long diagonal sliver, so
                // bound the work before starting rather than relying on maxTiles (empty cells create no tile).
                visits += (i1.toLong() - i0 + 1) * (j1.toLong() - j0 + 1)
                require(visits <= maxCellVisits) { "Clipping would visit more than $maxCellVisits tile cells at tile size $tileSizeM m" }
                for (i in i0..i1) for (j in j0..j1) {
                    var n = 3
                    for ((k, idx) in intArrayOf(a, b, c).withIndex()) { px[k] = v[3 * idx]; py[k] = v[3 * idx + 1]; pz[k] = v[3 * idx + 2] }
                    val x0 = gridOriginX + i * tileSizeM; val x1 = gridOriginX + (i + 1) * tileSizeM
                    val y0 = gridOriginY + j * tileSizeM; val y1 = gridOriginY + (j + 1) * tileSizeM
                    n = clipAxis(px, py, pz, n, qx, qy, qz, true, x0, keepAbove = true)
                    if (n >= 3) n = clipAxis(qx, qy, qz, n, px, py, pz, true, x1, keepAbove = false)
                    if (n >= 3) n = clipAxis(px, py, pz, n, qx, qy, qz, false, y0, keepAbove = true)
                    if (n >= 3) n = clipAxis(qx, qy, qz, n, px, py, pz, false, y1, keepAbove = false)
                    if (n < 3) continue
                    val tb = builder(i, j)
                    for (k in 1 until n - 1) tb.triangle(t, px[0], py[0], pz[0], px[k], py[k], pz[k], px[k + 1], py[k + 1], pz[k + 1], skipDegenerate = true)
                }
            }
            val tiles = builders.entries.sortedWith(compareBy<Map.Entry<TileKey, TileBuilder>> { it.key.j }.thenBy { it.key.i })
                .filter { it.value.triangles > 0 }
                .map { (k, b) -> b.build(k, gridOriginX + k.i * tileSizeM, gridOriginY + k.j * tileSizeM, tileSizeM) }
            return MeshTiling(tileSizeM, gridOriginX, gridOriginY, mode, tiles)
        }

        private fun checkedInt(d: Double): Int { require(d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) { "Too many cells for the tile size" }; return d.toInt() }

        /**
         * Keeps the part of the polygon with coordinate ≥ [c] ([keepAbove]) or ≤ [c] along x ([onX]) or y. Crossing points
         * are computed from the edge endpoints in lexicographic order, so the shared edge of two polygons crosses at the
         * same bits whichever polygon is clipped.
         */
        private fun clipAxis(x: DoubleArray, y: DoubleArray, z: DoubleArray, n: Int, ox: DoubleArray, oy: DoubleArray, oz: DoubleArray,
                             onX: Boolean, c: Double, keepAbove: Boolean): Int {
            fun inside(k: Int) = (if (onX) x[k] else y[k]).let { if (keepAbove) it >= c else it <= c }
            var m = 0
            for (k in 0 until n) {
                val l = (k + 1) % n
                val ik = inside(k); val il = inside(l)
                if (ik) { ox[m] = x[k]; oy[m] = y[k]; oz[m] = z[k]; m++ }
                if (ik != il) {
                    // Canonical order: the lexicographically smaller endpoint first.
                    val swap = x[k] > x[l] || (x[k] == x[l] && (y[k] > y[l] || (y[k] == y[l] && z[k] > z[l])))
                    val p = if (swap) l else k; val q = if (swap) k else l
                    val dp = (if (onX) x[p] else y[p]) - c; val dq = (if (onX) x[q] else y[q]) - c
                    val t = dp / (dp - dq)
                    ox[m] = if (onX) c else x[p] + t * (x[q] - x[p])
                    oy[m] = if (onX) y[p] + t * (y[q] - y[p]) else c
                    oz[m] = z[p] + t * (z[q] - z[p]); m++
                }
            }
            return m
        }
    }

    private class TileBuilder(val ox: Double, val oy: Double) {
        private val weld = HashMap<Triple<Long, Long, Long>, Int>()
        private var xyz = DoubleArray(96); private var nv = 0
        private var idx = IntArray(96); private var ni = 0
        private var src = IntArray(32)
        var triangles = 0; private set
        private var zMin = Double.POSITIVE_INFINITY; private var zMax = Double.NEGATIVE_INFINITY

        private fun vertex(x: Double, y: Double, z: Double): Int {
            val key = Triple(x.toRawBits(), y.toRawBits(), z.toRawBits())
            return weld.getOrPut(key) {
                if (3 * nv + 3 > xyz.size) xyz = xyz.copyOf(xyz.size * 2)
                xyz[3 * nv] = x - ox; xyz[3 * nv + 1] = y - oy; xyz[3 * nv + 2] = z
                zMin = minOf(zMin, z); zMax = maxOf(zMax, z)
                nv++
                nv - 1
            }
        }

        fun triangle(source: Int, ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, cx: Double, cy: Double, cz: Double,
                     skipDegenerate: Boolean = false) {
            if (skipDegenerate) {
                // Drop pieces with no area (a polygon touching the boundary at an edge or vertex).
                val ux = bx - ax; val uy = by - ay; val uz = bz - az; val wx = cx - ax; val wy = cy - ay; val wz = cz - az
                val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
                val scale = maxOf(ux * ux + uy * uy + uz * uz, wx * wx + wy * wy + wz * wz)
                if (nx * nx + ny * ny + nz * nz <= 1e-24 * scale * scale) return
            }
            val a = vertex(ax, ay, az); val b = vertex(bx, by, bz); val c = vertex(cx, cy, cz)
            if (a == b || b == c || a == c) return
            if (ni + 3 > idx.size) idx = idx.copyOf(idx.size * 2)
            idx[ni++] = a; idx[ni++] = b; idx[ni++] = c
            if (triangles == src.size) src = src.copyOf(src.size * 2)
            src[triangles++] = source
        }

        fun build(key: TileKey, x0: Double, y0: Double, s: Double): MeshTile =
            MeshTile(key, MeshBox(MeshPoint(x0, y0, zMin), MeshPoint(x0 + s, y0 + s, zMax)), MeshPoint(ox, oy, 0.0),
                TriangleMesh(xyz.copyOf(3 * nv), idx.copyOf(ni)), src.copyOf(triangles))
    }
}

