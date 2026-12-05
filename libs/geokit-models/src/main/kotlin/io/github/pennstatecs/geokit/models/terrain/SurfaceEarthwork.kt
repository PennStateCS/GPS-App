package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Cut and fill between an existing and a design surface over the plan area where both exist.
 *
 * Cut: existing above design (material removed). Fill: design above existing. Areas are plan (horizontal) areas.
 * [existingOnlyAreaM2] and [designOnlyAreaM2] are plan areas covered by one surface but not the other: volumes there are
 * not computed, so a large value means the surfaces do not share the intended footprint.
 */
public class SurfaceEarthwork internal constructor(
    public val cutM3: Double,
    public val fillM3: Double,
    public val cutAreaM2: Double,
    public val fillAreaM2: Double,
    public val overlapAreaM2: Double,
    public val existingOnlyAreaM2: Double,
    public val designOnlyAreaM2: Double,
    public val existingValidation: TerrainValidation,
    public val designValidation: TerrainValidation,
) {
    public val netM3: Double get() = cutM3 - fillM3
    /** True when both surfaces passed the edge checks; volumes over folded or overlapping faces are counted twice. */
    public val surfacesSingleValued: Boolean get() = existingValidation.isSingleValuedByEdges && designValidation.isSingleValuedByEdges
    override fun toString(): String = "SurfaceEarthwork(cut=$cutM3, fill=$fillM3, overlap=$overlapAreaM2, existingOnly=$existingOnlyAreaM2, designOnly=$designOnlyAreaM2)"
}

/**
 * Exact volumes between two triangulated surfaces (ENU metres, z up) by plan overlay: every existing triangle is
 * intersected in plan with each design triangle whose box overlaps it (convex clipping); on each intersection polygon
 * both surfaces are planar, so their difference is linear, and the polygon is split where it changes sign and integrated
 * exactly (area × mean of the vertex differences per fan triangle). Kahan-compensated sums.
 *
 * Both meshes should be single-valued over the footprint ([TerrainValidation]); the result carries their validations
 * and the method does not repair overlaps. Vertical faces contribute nothing. Coordinates are rebased to the existing
 * mesh's bounding-box centre internally, so projected magnitudes do not cost precision in the plan cross products.
 */
public object SurfaceEarthworks {
    public fun between(existing: TriangleMesh, design: TriangleMesh): SurfaceEarthwork {
        require(existing.triangleCount > 0 && design.triangleCount > 0) { "Both surfaces need triangles" }
        val box = existing.bounds()!!
        val ox = (box.min.x + box.max.x) / 2; val oy = (box.min.y + box.max.y) / 2
        val ev = existing.vertices(); val ef = existing.indices()
        val dv = design.vertices(); val df = design.indices()
        for (i in ev.indices step 3) { ev[i] -= ox; ev[i + 1] -= oy }
        for (i in dv.indices step 3) { dv[i] -= ox; dv[i + 1] -= oy }
        val grid = PlanGrid(dv, df)
        val cut = Kahan(); val fill = Kahan(); val ca = Kahan(); val fa = Kahan(); val overlap = Kahan()
        var existingArea = 0.0
        val poly = DoubleArray(2 * 16); val tmp = DoubleArray(2 * 16)
        val candidates = IntArrayList()
        for (t in 0 until ef.size / 3) {
            val a = ef[3 * t]; val b = ef[3 * t + 1]; val c = ef[3 * t + 2]
            val ex = doubleArrayOf(ev[3 * a], ev[3 * b], ev[3 * c]); val ey = doubleArrayOf(ev[3 * a + 1], ev[3 * b + 1], ev[3 * c + 1])
            val ez = doubleArrayOf(ev[3 * a + 2], ev[3 * b + 2], ev[3 * c + 2])
            val ePlane = plane(ex, ey, ez) ?: continue // vertical face: no plan extent
            existingArea += abs(area2(ex, ey)) / 2
            candidates.clear(); grid.query(ex.min(), ey.min(), ex.max(), ey.max(), candidates)
            for (k in 0 until candidates.size) {
                val d = candidates[k]
                val p = df[3 * d]; val q = df[3 * d + 1]; val r = df[3 * d + 2]
                val dx = doubleArrayOf(dv[3 * p], dv[3 * q], dv[3 * r]); val dy = doubleArrayOf(dv[3 * p + 1], dv[3 * q + 1], dv[3 * r + 1])
                val dz = doubleArrayOf(dv[3 * p + 2], dv[3 * q + 2], dv[3 * r + 2])
                val dPlane = plane(dx, dy, dz) ?: continue
                // Clip the existing triangle (counter-clockwise) by the design triangle's three edges.
                var n = 3
                val ccwE = area2(ex, ey) > 0
                for (i in 0..2) { val j = if (ccwE) i else 2 - i; poly[2 * i] = ex[j]; poly[2 * i + 1] = ey[j] }
                val ccwD = area2(dx, dy) > 0
                for (i in 0..2) {
                    val i0 = if (ccwD) i else 2 - i; val i1 = if (ccwD) (i + 1) % 3 else (4 - i) % 3
                    n = clip(poly, n, tmp, dx[i0], dy[i0], dx[i1], dy[i1])
                    if (n < 3) break
                }
                if (n < 3) continue
                // Difference h = existing − design on each polygon vertex; integrate h⁺ (cut) and h⁻ (fill) exactly.
                val x0 = poly[0]; val y0 = poly[1]
                val h0 = ePlane.z(x0, y0) - dPlane.z(x0, y0)
                for (i in 1 until n - 1) {
                    val x1 = poly[2 * i]; val y1 = poly[2 * i + 1]; val x2 = poly[2 * i + 2]; val y2 = poly[2 * i + 3]
                    val ar = abs((x1 - x0) * (y2 - y0) - (y1 - y0) * (x2 - x0)) / 2
                    if (ar == 0.0) continue
                    overlap.add(ar)
                    val h1 = ePlane.z(x1, y1) - dPlane.z(x1, y1); val h2 = ePlane.z(x2, y2) - dPlane.z(x2, y2)
                    signedParts(ar, h0, h1, h2, cut, fill, ca, fa)
                }
            }
        }
        var designArea = 0.0
        for (t in 0 until df.size / 3) {
            val p = df[3 * t]; val q = df[3 * t + 1]; val r = df[3 * t + 2]
            designArea += abs((dv[3 * q] - dv[3 * p]) * (dv[3 * r + 1] - dv[3 * p + 1]) - (dv[3 * q + 1] - dv[3 * p + 1]) * (dv[3 * r] - dv[3 * p])) / 2
        }
        val ov = overlap.value
        return SurfaceEarthwork(cut.value, fill.value, ca.value, fa.value, ov, max(0.0, existingArea - ov), max(0.0, designArea - ov),
            TerrainValidation.of(existing), TerrainValidation.of(design))
    }

    /**
     * Splits a triangle of plan area [ar] with linear h (vertex values h0, h1, h2) into h ≥ 0 and h ≤ 0 parts and adds
     * ∫h⁺ to cut, ∫h⁻ to fill, with their areas. Uses the closed forms for a linear function on a triangle cut by its
     * zero line (sub-triangle of the lone-sign vertex has area ar·f₁f₂, where fᵢ are the edge fractions to the zero).
     */
    private fun signedParts(ar: Double, h0: Double, h1: Double, h2: Double, cut: Kahan, fill: Kahan, ca: Kahan, fa: Kahan) {
        val h = doubleArrayOf(h0, h1, h2)
        val pos = h.count { it > 0 }; val neg = h.count { it < 0 }
        if (neg == 0) { cut.add(ar * (h0 + h1 + h2) / 3); if (pos > 0) ca.add(ar); return }
        if (pos == 0) { fill.add(-ar * (h0 + h1 + h2) / 3); fa.add(ar); return }
        // Mixed signs: exactly one vertex is positive (the others ≤ 0) or exactly one is negative (the others > 0).
        val lonePositive = pos == 1
        val lone = if (lonePositive) h.indexOfFirst { it > 0 } else h.indexOfFirst { it < 0 }
        val hl = h[lone]; val o1 = h[(lone + 1) % 3]; val o2 = h[(lone + 2) % 3]
        val f1 = hl / (hl - o1); val f2 = hl / (hl - o2) // fractions along lone→other edges to the zero crossing
        val subArea = ar * f1 * f2
        val subVol = subArea * hl / 3 // linear h: zero at the two crossings, hl at the lone vertex
        val totalVol = ar * (h0 + h1 + h2) / 3
        val restVol = totalVol - subVol; val restArea = ar - subArea
        if (lonePositive) { cut.add(subVol); ca.add(subArea); fill.add(max(0.0, -restVol)); fa.add(restArea) }
        else { fill.add(-subVol); fa.add(subArea); cut.add(max(0.0, restVol)); ca.add(restArea) }
    }

    private class Plane(val a: Double, val b: Double, val c: Double) { fun z(x: Double, y: Double) = a * x + b * y + c }

    private fun plane(x: DoubleArray, y: DoubleArray, z: DoubleArray): Plane? {
        val det = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])
        val scale = max(max(sq(x[1] - x[0], y[1] - y[0]), sq(x[2] - x[0], y[2] - y[0])), sq(x[2] - x[1], y[2] - y[1]))
        if (abs(det) <= 1e-12 * scale) return null
        val a = ((z[1] - z[0]) * (y[2] - y[0]) - (z[2] - z[0]) * (y[1] - y[0])) / det
        val b = ((x[1] - x[0]) * (z[2] - z[0]) - (x[2] - x[0]) * (z[1] - z[0])) / det
        return Plane(a, b, z[0] - a * x[0] - b * y[0])
    }

    private fun sq(a: Double, b: Double) = a * a + b * b
    private fun area2(x: DoubleArray, y: DoubleArray) = (x[1] - x[0]) * (y[2] - y[0]) - (x[2] - x[0]) * (y[1] - y[0])

    /** Sutherland–Hodgman: keep the part of the polygon left of the directed edge (ax, ay) → (bx, by). */
    private fun clip(poly: DoubleArray, n: Int, tmp: DoubleArray, ax: Double, ay: Double, bx: Double, by: Double): Int {
        fun side(x: Double, y: Double) = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
        var m = 0
        for (i in 0 until n) {
            val px = poly[2 * i]; val py = poly[2 * i + 1]; val j = (i + 1) % n
            val qx = poly[2 * j]; val qy = poly[2 * j + 1]
            val sp = side(px, py); val sq = side(qx, qy)
            if (sp >= 0) { tmp[2 * m] = px; tmp[2 * m + 1] = py; m++ }
            if ((sp >= 0) != (sq >= 0) && sp != sq) {
                val t = sp / (sp - sq)
                tmp[2 * m] = px + t * (qx - px); tmp[2 * m + 1] = py + t * (qy - py); m++
            }
        }
        System.arraycopy(tmp, 0, poly, 0, 2 * m)
        return m
    }

    private class Kahan {
        var value = 0.0; private var c = 0.0
        fun add(x: Double) { val y = x - c; val t = value + y; c = (t - value) - y; value = t }
    }

    private class IntArrayList {
        var a = IntArray(16); var size = 0
        fun clear() { size = 0 }
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int) = a[i]
    }

    /** At most this many (triangle, cell) entries in the design's plan grid (400 MB of Int). */
    internal const val MAX_GRID_ENTRIES: Long = 100_000_000L

    /** Uniform plan grid of triangle bounding boxes; each triangle is listed in every cell its box touches. */
    private class PlanGrid(private val v: DoubleArray, private val f: IntArray) {
        private val minX: Double; private val minY: Double; private val cell: Double; private val nx: Int; private val ny: Int
        private val start: IntArray; private val items: IntArray
        private val mark = IntArray(f.size / 3); private var stamp = 0

        init {
            var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
            for (i in v.indices step 3) { x0 = min(x0, v[i]); x1 = max(x1, v[i]); y0 = min(y0, v[i + 1]); y1 = max(y1, v[i + 1]) }
            val t = f.size / 3
            val w = max(x1 - x0, 1e-9); val h = max(y1 - y0, 1e-9)
            cell = max(sqrt(w * h / t) * 1.5, 1e-9)
            nx = min(4096, max(1, ceil(w / cell).toInt())); ny = min(4096, max(1, ceil(h / cell).toInt()))
            minX = x0; minY = y0
            val counts = IntArray(nx * ny + 1)
            fun cells(tri: Int, visit: (Int) -> Unit) {
                val a = f[3 * tri]; val b = f[3 * tri + 1]; val c = f[3 * tri + 2]
                val lx = min(v[3 * a], min(v[3 * b], v[3 * c])); val hx = max(v[3 * a], max(v[3 * b], v[3 * c]))
                val ly = min(v[3 * a + 1], min(v[3 * b + 1], v[3 * c + 1])); val hy = max(v[3 * a + 1], max(v[3 * b + 1], v[3 * c + 1]))
                for (i in cx(lx)..cx(hx)) for (j in cy(ly)..cy(hy)) visit(j * nx + i)
            }
            // Each triangle is listed once per cell its box touches: large triangles over a fine grid (set by many small
            // ones) can need more entries than an IntArray holds. Count in Long and refuse before allocating.
            var entries = 0L
            for (tri in 0 until t) cells(tri) { counts[it + 1]++; entries++ }
            require(entries <= MAX_GRID_ENTRIES) {
                "Design surface needs $entries plan-grid entries (limit $MAX_GRID_ENTRIES): triangle sizes vary too widely"
            }
            for (k in 1..nx * ny) counts[k] += counts[k - 1]
            start = counts.copyOf(); items = IntArray(counts[nx * ny])
            val fillPos = counts.copyOf()
            for (tri in 0 until t) cells(tri) { items[fillPos[it]++] = tri }
        }

        private fun cx(x: Double) = ((x - minX) / cell).toInt().coerceIn(0, nx - 1)
        private fun cy(y: Double) = ((y - minY) / cell).toInt().coerceIn(0, ny - 1)

        fun query(lx: Double, ly: Double, hx: Double, hy: Double, out: IntArrayList) {
            stamp++
            for (i in cx(lx)..cx(hx)) for (j in cy(ly)..cy(hy)) {
                val k = j * nx + i
                for (p in start[k] until start[k + 1]) { val tri = items[p]; if (mark[tri] != stamp) { mark[tri] = stamp; out.add(tri) } }
            }
        }
    }
}
