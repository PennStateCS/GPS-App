package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.abs
import kotlin.math.max

/**
 * Horizontal convex-hull coverage of the fit points. Unweighted by design: this describes
 * spatial extent, not leverage, uncertainty, or an acceptance threshold. An exterior check
 * is useful evidence about extrapolation, not a failed check. No polygon is reported for
 * numerically degenerate geometry. Boundary tolerance is dimensionless numerical roundoff
 * allowance in normalized coordinates, not a surveying tolerance.
 */
public object HorizontalControlCoverage {
    private const val EPS = 1e-12
    private data class Point(val x: Double, val y: Double)
    private fun cross(a: Point, b: Point, c: Point): Double =
        (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)

    /** Number of checks strictly outside the fit hull; null if no meaningful area is available.
     * O(n log n + m log n) for n fits and m checks.
     */
    public fun outsideCount(fit: List<CalibrationPoint>, check: List<CalibrationPoint>): Int? = coverage(fit,check)?.second?.count { it }

    /** Hull vertices in original ENU, and one exterior flag per independent check. */
    public fun coverage(fit: List<CalibrationPoint>, check: List<CalibrationPoint>): Pair<List<CalibrationPoint>,List<Boolean>>? {
        if (fit.size < 3 || (fit+check).any { !it.eastM.isFinite() || !it.northM.isFinite() }) return null
        val origin = fit.first()
        val scale = fit.maxOf { max(abs(it.eastM-origin.eastM),abs(it.northM-origin.northM)) }
        if (!scale.isFinite() || scale <= 0.0) return null
        fun normalize(p: CalibrationPoint) = Point(
            (p.eastM-origin.eastM)/scale,(p.northM-origin.northM)/scale)
        val original=fit.associateBy(::normalize)
        val points = original.keys.sortedWith(compareBy<Point> { it.x }.thenBy { it.y })
        if (points.size < 3) return null
        fun half(sequence: List<Point>): MutableList<Point> {
            val result = ArrayList<Point>()
            for (p in sequence) {
                while (result.size >= 2 && cross(result[result.lastIndex-1],result.last(),p) <= 0.0)
                    result.removeAt(result.lastIndex)
                result.add(p)
            }
            return result
        }
        val lower = half(points)
        val upper = half(points.asReversed())
        lower.removeAt(lower.lastIndex)
        upper.removeAt(upper.lastIndex)
        val hull = lower + upper
        if (hull.size < 3) return null
        val start = hull.first()
        val twiceArea = (1 until hull.lastIndex).sumOf { cross(start,hull[it],hull[it+1]) }
        if (!twiceArea.isFinite() || twiceArea <= EPS) return null
        val minX = hull.minOf { it.x }; val maxX = hull.maxOf { it.x }
        val minY = hull.minOf { it.y }; val maxY = hull.maxOf { it.y }
        fun contains(p: Point): Boolean {
            // Bounding box first also safely handles a check so distant its normalized
            // coordinate overflows: it is definitely outside the finite fit hull.
            if (!p.x.isFinite() || !p.y.isFinite() ||
                p.x < minX-EPS || p.x > maxX+EPS || p.y < minY-EPS || p.y > maxY+EPS)
                return false
            if (cross(start,hull[1],p) < -EPS || cross(start,hull.last(),p) > EPS)
                return false
            // Find the fan triangle containing the direction from start to p.
            var low = 1
            var high = hull.lastIndex
            while (high-low > 1) {
                val mid = (low+high)/2
                if (cross(start,hull[mid],p) >= 0.0) low=mid else high=mid
            }
            return cross(hull[low],hull[high],p) >= -EPS
        }
        return hull.map { original.getValue(it) } to check.map { !contains(normalize(it)) }
    }
}
