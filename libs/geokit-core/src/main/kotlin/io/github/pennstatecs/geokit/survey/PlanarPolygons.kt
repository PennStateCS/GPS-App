package io.github.pennstatecs.geokit.survey

import kotlin.math.abs
import kotlin.math.hypot

/** Point-in-polygon classification. */
public enum class Containment { INSIDE, OUTSIDE, BOUNDARY }

/**
 * Planar polygon and point-set operations in one metre frame. Polygons are vertex lists with implicit closure (a
 * repeated closing vertex is accepted and dropped). Every computation is made relative to the first vertex so that
 * large grid coordinates keep their precision.
 */
public object PlanarPolygons {
    /**
     * Area centroid of a simple polygon (either winding). Throws for (near-)zero area, where the centroid is undefined.
     * Self-intersecting input gives the centroid of the signed area, which is generally meaningless: check [isSimple].
     */
    public fun centroid(vertices: List<SurveyPoint2D>): SurveyPoint2D {
        val v = ring(vertices)
        val o = v[0]
        var a2 = 0.0; var cx = 0.0; var cy = 0.0; var scale = 0.0
        for (i in v.indices) {
            val p = v[i]; val q = v[(i + 1) % v.size]
            val px = p.eastM - o.eastM; val py = p.northM - o.northM; val qx = q.eastM - o.eastM; val qy = q.northM - o.northM
            val cross = px * qy - qx * py
            a2 += cross; cx += (px + qx) * cross; cy += (py + qy) * cross
            scale += abs(cross)
        }
        require(abs(a2) > 1e-12 * scale && a2 != 0.0) { "Polygon has no area; the centroid is undefined" }
        return SurveyPoint2D(o.eastM + cx / (3 * a2), o.northM + cy / (3 * a2))
    }

    /**
     * Classify [point] against a simple polygon. Points within [boundaryToleranceM] of an edge are [Containment.BOUNDARY];
     * otherwise the winding number decides (non-zero: inside), so the result does not depend on vertex order.
     */
    public fun contains(vertices: List<SurveyPoint2D>, point: SurveyPoint2D, boundaryToleranceM: Double = 0.0): Containment {
        require(boundaryToleranceM.isFinite() && boundaryToleranceM >= 0) { "Tolerance must be finite and non-negative" }
        val v = ring(vertices)
        val x = point.eastM; val y = point.northM
        var winding = 0
        for (i in v.indices) {
            val ax = v[i].eastM - x; val ay = v[i].northM - y
            val b = v[(i + 1) % v.size]; val bx = b.eastM - x; val by = b.northM - y
            if (segmentDistance(ax, ay, bx, by) <= boundaryToleranceM) return Containment.BOUNDARY
            val cross = ax * by - bx * ay
            if (ay <= 0) { if (by > 0 && cross > 0) winding++ } else { if (by <= 0 && cross < 0) winding-- }
        }
        return if (winding != 0) Containment.INSIDE else Containment.OUTSIDE
    }

    /**
     * True when no two non-adjacent edges touch or cross and no adjacent edges overlap. O(n²): intended for survey
     * parcels and site boundaries (hundreds of vertices), not large datasets.
     */
    public fun isSimple(vertices: List<SurveyPoint2D>): Boolean {
        val v = ring(vertices); val n = v.size
        val o = v[0]
        val xs = DoubleArray(n) { v[it].eastM - o.eastM }; val ys = DoubleArray(n) { v[it].northM - o.northM }
        for (i in 0 until n) for (j in i + 1 until n) {
            val adjacent = j == i + 1 || (i == 0 && j == n - 1)
            val a0 = i; val a1 = (i + 1) % n; val b0 = j; val b1 = (j + 1) % n
            if (adjacent) {
                // Adjacent edges share one vertex; they overlap only if collinear and folding back.
                val shared = if (a1 == b0) a1 else a0
                val p = if (shared == a1) a0 else a1; val q = if (shared == b0) b1 else b0
                val ux = xs[p] - xs[shared]; val uy = ys[p] - ys[shared]; val wx = xs[q] - xs[shared]; val wy = ys[q] - ys[shared]
                if (orient(0.0, 0.0, ux, uy, wx, wy) == 0 && ux * wx + uy * wy > 0) return false
            } else if (segmentsTouch(xs[a0], ys[a0], xs[a1], ys[a1], xs[b0], ys[b0], xs[b1], ys[b1])) return false
        }
        return true
    }

    /**
     * Convex hull by Andrew's monotone chain: counter-clockwise, starting at the lowest-east (then lowest-north) point,
     * with collinear boundary points omitted. Duplicates are ignored. Fewer than three distinct non-collinear points
     * return the distinct extreme points (0, 1 or 2).
     */
    public fun convexHull(points: List<SurveyPoint2D>): List<SurveyPoint2D> {
        if (points.isEmpty()) return emptyList()
        val o = points[0]
        val s = points.distinctBy { it.eastM to it.northM }.sortedWith(compareBy<SurveyPoint2D> { it.eastM }.thenBy { it.northM })
        if (s.size < 3) return s
        fun cross(a: SurveyPoint2D, b: SurveyPoint2D, c: SurveyPoint2D) =
            orient(a.eastM - o.eastM, a.northM - o.northM, b.eastM - o.eastM, b.northM - o.northM, c.eastM - o.eastM, c.northM - o.northM)
        val hull = ArrayList<SurveyPoint2D>()
        for (pass in 0..1) {
            val start = hull.size
            for (p in if (pass == 0) s else s.asReversed()) {
                while (hull.size >= start + 2 && cross(hull[hull.size - 2], hull[hull.size - 1], p) <= 0) hull.removeAt(hull.size - 1)
                hull.add(p)
            }
            hull.removeAt(hull.size - 1)
        }
        return java.util.Collections.unmodifiableList(hull)
    }

    private fun ring(vertices: List<SurveyPoint2D>): List<SurveyPoint2D> {
        require(vertices.size >= 3) { "A polygon needs at least three vertices" }
        val f = vertices.first(); val l = vertices.last()
        val v = if (vertices.size > 3 && f.eastM == l.eastM && f.northM == l.northM) vertices.dropLast(1) else vertices
        require(v.size >= 3) { "A polygon needs at least three distinct vertices" }
        for (i in v.indices) { val a = v[i]; val b = v[(i + 1) % v.size]; require(a.eastM != b.eastM || a.northM != b.northM) { "Consecutive vertices $i coincide" } }
        return v
    }

    /** Distance from the origin to segment a–b (coordinates already relative to the query point). */
    private fun segmentDistance(ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val c = t.coerceIn(0.0, 1.0)
        return hypot(ax + dx * c, ay + dy * c)
    }

    /**
     * Sign of the orientation of (a, b, c): +1 counter-clockwise, −1 clockwise, 0 collinear to rounding. The rounding
     * band is a relative bound on the computed cross product (about 4 ulp of its terms), not exact arithmetic.
     */
    private fun orient(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Int {
        val l = (bx - ax) * (cy - ay); val r = (by - ay) * (cx - ax)
        val det = l - r
        val bound = 4 * Math.ulp(1.0) * (abs(l) + abs(r))
        return if (det > bound) 1 else if (det < -bound) -1 else 0
    }

    private fun onSegment(ax: Double, ay: Double, bx: Double, by: Double, px: Double, py: Double) =
        px >= minOf(ax, bx) && px <= maxOf(ax, bx) && py >= minOf(ay, by) && py <= maxOf(ay, by)

    private fun segmentsTouch(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Boolean {
        val o1 = orient(ax, ay, bx, by, cx, cy); val o2 = orient(ax, ay, bx, by, dx, dy)
        val o3 = orient(cx, cy, dx, dy, ax, ay); val o4 = orient(cx, cy, dx, dy, bx, by)
        if (o1 != o2 && o3 != o4 && o1 != 0 && o2 != 0 && o3 != 0 && o4 != 0) return true
        return (o1 == 0 && onSegment(ax, ay, bx, by, cx, cy)) || (o2 == 0 && onSegment(ax, ay, bx, by, dx, dy)) ||
            (o3 == 0 && onSegment(cx, cy, dx, dy, ax, ay)) || (o4 == 0 && onSegment(cx, cy, dx, dy, bx, by))
    }
}
