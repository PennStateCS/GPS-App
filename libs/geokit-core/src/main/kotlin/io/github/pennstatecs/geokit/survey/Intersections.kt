package io.github.pennstatecs.geokit.survey

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An intersection point. [parameterA] and [parameterB] are signed distances along the first and second line from
 * their given points (negative: behind the point, against the bearing); null for a circle.
 */
public class IntersectionPoint internal constructor(
    public val point: SurveyPoint2D,
    public val parameterA: Double?,
    public val parameterB: Double?,
)

/**
 * Result of a line or circle intersection. [tangent] is true when two solutions coincide to rounding (a tangent line or
 * touching circles); [points] then holds the single touching point. [points] is empty when there is no intersection.
 */
public class IntersectionResult internal constructor(points: List<IntersectionPoint>, public val tangent: Boolean) {
    public val points: List<IntersectionPoint> = java.util.Collections.unmodifiableList(ArrayList(points))
}

/**
 * Coordinate-geometry intersections in one planar metre frame, bearings clockwise from grid north (degrees).
 *
 * All computations are made relative to the first given point, so large grid coordinates do not lose precision.
 * "Coincide to rounding" uses a relative tolerance of [RELATIVE_TOLERANCE] times the problem's own length scale; a
 * nearly tangent configuration is ill-conditioned (a small change in the inputs moves the points a long way), and the
 * caller should treat such results with care.
 */
public object Intersections {
    public const val RELATIVE_TOLERANCE: Double = 1e-12

    /**
     * Bearing–bearing intersection of two infinite lines through [a] and [b]. Empty when the lines are parallel to
     * rounding (including coincident lines, which have no unique intersection).
     */
    public fun bearingBearing(a: SurveyPoint2D, bearingADeg: Double, b: SurveyPoint2D, bearingBDeg: Double): IntersectionResult {
        require(bearingADeg.isFinite() && bearingBDeg.isFinite()) { "Bearings must be finite" }
        val (ua, va) = dir(bearingADeg); val (ub, vb) = dir(bearingBDeg)
        val dx = b.eastM - a.eastM; val dy = b.northM - a.northM
        val den = ua * vb - va * ub   // sine of the angle between the lines
        if (abs(den) <= RELATIVE_TOLERANCE) return IntersectionResult(emptyList(), false)
        val ta = (dx * vb - dy * ub) / den
        val tb = (dx * va - dy * ua) / den
        return IntersectionResult(listOf(IntersectionPoint(SurveyPoint2D(a.eastM + ua * ta, a.northM + va * ta), ta, tb)), false)
    }

    /**
     * Bearing–distance intersection: the line through [a] on [bearingDeg] and the circle of [radiusM] about [centre].
     * Points are ordered by their parameter along the line.
     */
    public fun bearingDistance(a: SurveyPoint2D, bearingDeg: Double, centre: SurveyPoint2D, radiusM: Double): IntersectionResult {
        require(bearingDeg.isFinite()) { "Bearing must be finite" }
        require(radiusM.isFinite() && radiusM >= 0) { "Radius must be finite and non-negative" }
        val (u, v) = dir(bearingDeg)
        val cx = centre.eastM - a.eastM; val cy = centre.northM - a.northM
        val along = cx * u + cy * v                 // foot of the perpendicular from the centre
        val perp = cx * v - cy * u                  // signed perpendicular distance from the line to the centre
        val scale = maxOf(radiusM, abs(perp), hypot(cx, cy))
        val gap = radiusM - abs(perp)
        fun at(t: Double) = IntersectionPoint(SurveyPoint2D(a.eastM + u * t, a.northM + v * t), t, null)
        return when {
            gap < -RELATIVE_TOLERANCE * scale -> IntersectionResult(emptyList(), false)
            gap <= RELATIVE_TOLERANCE * scale -> IntersectionResult(listOf(at(along)), true)
            else -> {
                // half-chord = √(r² − p²) = √((r − |p|)(r + |p|)), without cancellation.
                val h = sqrt(gap * (radiusM + abs(perp)))
                IntersectionResult(listOf(at(along - h), at(along + h)), false)
            }
        }
    }

    /**
     * Distance–distance intersection of two circles. With two points, the first lies to the RIGHT of the direction
     * from [c1] to [c2] (the convention used for offsets in this package). Concentric circles give no points.
     */
    public fun distanceDistance(c1: SurveyPoint2D, r1: Double, c2: SurveyPoint2D, r2: Double): IntersectionResult {
        require(r1.isFinite() && r1 >= 0 && r2.isFinite() && r2 >= 0) { "Radii must be finite and non-negative" }
        val dx = c2.eastM - c1.eastM; val dy = c2.northM - c1.northM
        val d = hypot(dx, dy)
        val scale = maxOf(d, r1, r2)
        if (d <= RELATIVE_TOLERANCE * scale) return IntersectionResult(emptyList(), false)
        val outer = d - (r1 + r2)          // > 0: apart
        val inner = abs(r1 - r2) - d       // > 0: one inside the other
        val tol = RELATIVE_TOLERANCE * scale
        if (outer > tol || inner > tol) return IntersectionResult(emptyList(), false)
        val ux = dx / d; val uy = dy / d
        val a = (d * d + r1 * r1 - r2 * r2) / (2 * d)   // distance from c1 along c1→c2 to the chord
        if (outer >= -tol || inner >= -tol) {
            val t = if (outer >= -tol) r1 else if (r1 >= r2) r1 else -r1
            return IntersectionResult(listOf(IntersectionPoint(SurveyPoint2D(c1.eastM + ux * t, c1.northM + uy * t), null, null)), true)
        }
        // h² = r1² − a², factored as (r1 − a)(r1 + a).
        val h = sqrt(maxOf(0.0, (r1 - a) * (r1 + a)))
        val mx = c1.eastM + ux * a; val my = c1.northM + uy * a
        // Right of (ux, uy) in east-north is (uy, −ux).
        return IntersectionResult(listOf(
            IntersectionPoint(SurveyPoint2D(mx + uy * h, my - ux * h), null, null),
            IntersectionPoint(SurveyPoint2D(mx - uy * h, my + ux * h), null, null)), false)
    }

    /** Polar to Cartesian: the point at [distanceM] on [bearingDeg] from [origin]. Same as [SurveyGeometry.forward]. */
    public fun fromPolar(origin: SurveyPoint2D, distanceM: Double, bearingDeg: Double): SurveyPoint2D = SurveyGeometry.forward(origin, distanceM, bearingDeg)

    /** Cartesian to polar: (distance, bearing) from [origin] to [target]; bearing null for coincident points. */
    public fun toPolar(origin: SurveyPoint2D, target: SurveyPoint2D): Pair<Double, Double?> =
        SurveyGeometry.inverse(origin, target).let { it.distanceM to it.bearingDeg }

    private fun dir(bearingDeg: Double): Pair<Double, Double> {
        val r = Math.toRadians(bearingDeg % 360)
        return sin(r) to cos(r)   // (east, north)
    }
}
