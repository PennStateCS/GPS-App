package io.github.pennstatecs.geokit.survey

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/*
 * Conventions for horizontal alignments (grid east/north, metres):
 *
 * - Bearing: degrees clockwise from grid north, in [0, 360). This is the surveying convention.
 * - Mathematical angle: radians counter-clockwise from grid east. Bearing = 90° − angle.
 * - Offset: perpendicular distance, positive to the RIGHT of the direction of increasing station.
 * - Signed curvature κ: +1/R for a curve turning LEFT (counter-clockwise), −1/R turning RIGHT (clockwise), 0 on a line.
 * - Station: distance along the alignment (arc length on curves) plus the alignment's start station.
 */

/** Position, direction and curvature at a distance along an element or alignment. */
public class AlignmentPoint internal constructor(
    public val eastM: Double,
    public val northM: Double,
    /** Grid bearing of the tangent, degrees clockwise from north, [0, 360). */
    public val bearingDeg: Double,
    /** Signed curvature, 1/m (+ left, − right). */
    public val curvature: Double,
)

/** Projection of a point onto one element. [along] is clamped to [0, length]; [distance] is to the clamped point. */
public class ElementProjection internal constructor(
    public val along: Double,
    public val offset: Double,
    public val distance: Double,
    /** True when the perpendicular foot lies within the element (not clamped to an end). */
    public val interior: Boolean,
    /** True when every point of the element is equally close (a point at an arc's centre). */
    public val degenerate: Boolean,
)

/** One horizontal geometry element. Elements are immutable. */
public sealed class HorizontalElement {
    public abstract val lengthM: Double
    public abstract val startEastM: Double
    public abstract val startNorthM: Double
    public abstract fun pointAt(along: Double, offset: Double = 0.0): AlignmentPoint
    public abstract fun project(eastM: Double, northM: Double): ElementProjection

    public val end: AlignmentPoint get() = pointAt(lengthM)
    public val start: AlignmentPoint get() = pointAt(0.0)

    /** A straight segment from (startEast, startNorth) to (endEast, endNorth). */
    public class Line(override val startEastM: Double, override val startNorthM: Double, public val endEastM: Double, public val endNorthM: Double) : HorizontalElement() {
        override val lengthM: Double = hypot(endEastM - startEastM, endNorthM - startNorthM)
        private val ue: Double; private val un: Double
        init {
            require(listOf(startEastM, startNorthM, endEastM, endNorthM).all(Double::isFinite)) { "Coordinates must be finite" }
            require(lengthM > 1e-9 * maxOf(1.0, abs(startEastM), abs(startNorthM))) { "Line has (near) zero length" }
            ue = (endEastM - startEastM) / lengthM; un = (endNorthM - startNorthM) / lengthM
        }
        override fun pointAt(along: Double, offset: Double): AlignmentPoint {
            require(along.isFinite() && offset.isFinite())
            // Right-hand normal of (ue, un) is (un, −ue).
            return AlignmentPoint(startEastM + ue * along + un * offset, startNorthM + un * along - ue * offset, bearing(ue, un), 0.0)
        }
        /** Unclamped along-distance (may be negative or exceed the length), for end extensions. */
        internal fun alongUnclamped(e: Double, n: Double) = (e - startEastM) * ue + (n - startNorthM) * un
        internal fun rightOffset(e: Double, n: Double) = (e - startEastM) * un - (n - startNorthM) * ue
        override fun project(eastM: Double, northM: Double): ElementProjection {
            val a = alongUnclamped(eastM, northM); val o = rightOffset(eastM, northM)
            val c = a.coerceIn(0.0, lengthM)
            return ElementProjection(c, o, hypot(a - c, o), a == c, false)
        }
        override fun toString(): String = "Line($startEastM, $startNorthM → $endEastM, $endNorthM)"
    }

    /**
     * A circular arc starting at (startEast, startNorth) about (centreEast, centreNorth), of arc length [lengthM],
     * turning [clockwise] (right) or counter-clockwise (left). The radius is the start-to-centre distance. Arc length up
     * to a full circle (2πR) is allowed.
     */
    public class Arc(
        override val startEastM: Double, override val startNorthM: Double,
        public val centreEastM: Double, public val centreNorthM: Double,
        override val lengthM: Double, public val clockwise: Boolean,
    ) : HorizontalElement() {
        public val radiusM: Double = hypot(startEastM - centreEastM, startNorthM - centreNorthM)
        private val phi0: Double = atan2(startNorthM - centreNorthM, startEastM - centreEastM)
        private val dir = if (clockwise) -1.0 else 1.0
        public val sweepRad: Double get() = lengthM / radiusM
        init {
            require(listOf(startEastM, startNorthM, centreEastM, centreNorthM, lengthM).all(Double::isFinite)) { "Values must be finite" }
            require(radiusM > 1e-6) { "Radius must be positive" }
            require(lengthM > 0.0 && lengthM <= 2 * PI * radiusM * (1 + 1e-12)) { "Arc length must be in (0, 2πR]" }
        }
        override fun pointAt(along: Double, offset: Double): AlignmentPoint {
            require(along.isFinite() && offset.isFinite())
            val phi = phi0 + dir * along / radiusM
            // Right of travel is away from the centre on a left (CCW) curve and toward it on a right (CW) curve.
            val r = radiusM + dir * offset
            val tangent = phi + dir * PI / 2
            return AlignmentPoint(centreEastM + r * cos(phi), centreNorthM + r * sin(phi), bearing(cos(tangent), sin(tangent)), dir / radiusM)
        }
        override fun project(eastM: Double, northM: Double): ElementProjection {
            val de = eastM - centreEastM; val dn = northM - centreNorthM
            val rho = hypot(de, dn)
            if (rho == 0.0) return ElementProjection(0.0, dir * -radiusM, radiusM, false, true)
            var delta = dir * (atan2(dn, de) - phi0)
            delta %= 2 * PI; if (delta < 0) delta += 2 * PI
            val sweep = sweepRad
            if (delta <= sweep) return ElementProjection(delta * radiusM, dir * (rho - radiusM), abs(rho - radiusM), true, false)
            // Outside the swept angle: nearest end.
            val s = start; val e = end
            val ds = hypot(eastM - s.eastM, northM - s.northM); val dEnd = hypot(eastM - e.eastM, northM - e.northM)
            return if (ds <= dEnd) ElementProjection(0.0, dir * (rho - radiusM), ds, false, false)
            else ElementProjection(lengthM, dir * (rho - radiusM), dEnd, false, false)
        }
        override fun toString(): String = "Arc(R=$radiusM, L=$lengthM, ${if (clockwise) "CW" else "CCW"})"

        public companion object {
            /**
             * Arc from start to end about a centre (LandXML `Curve` style). Validates that start and end are equidistant
             * from the centre within [toleranceM]; the arc runs [clockwise] or not from start to end.
             */
            public fun fromStartEndCentre(startE: Double, startN: Double, endE: Double, endN: Double, centreE: Double, centreN: Double,
                                          clockwise: Boolean, toleranceM: Double = 1e-6): Arc {
                val r0 = hypot(startE - centreE, startN - centreN); val r1 = hypot(endE - centreE, endN - centreN)
                require(abs(r0 - r1) <= toleranceM) { "Start and end radii differ by ${abs(r0 - r1)} m" }
                val a0 = atan2(startN - centreN, startE - centreE); val a1 = atan2(endN - centreN, endE - centreE)
                var sweep = (if (clockwise) a0 - a1 else a1 - a0) % (2 * PI)
                if (sweep <= 0) sweep += 2 * PI   // coincident start and end: full circle
                return Arc(startE, startN, centreE, centreN, sweep * r0, clockwise)
            }
        }
    }

    internal companion object {
        fun bearing(ue: Double, un: Double): Double {
            val b = Math.toDegrees(atan2(ue, un))
            return if (b < 0) b + 360.0 else if (b >= 360.0) b - 360.0 else b
        }
    }
}

/** A gap or kink between consecutive elements. */
public class AlignmentDiscontinuity internal constructor(
    /** Elements [index] and [index] + 1. */
    public val index: Int,
    public val gapM: Double,
    /** Change of bearing at the joint, degrees in (−180, 180]; nonzero means the tangent is not continuous. */
    public val deflectionDeg: Double,
)

/** Station and offset with ambiguity information. */
public class AlignmentStationOffset internal constructor(
    public val stationM: Double,
    public val offsetM: Double,
    public val distanceM: Double,
    public val elementIndex: Int,
    public val beyondStart: Boolean,
    public val beyondEnd: Boolean,
    /**
     * Other stations (ascending) whose projections are equally close within the tolerance, for example a point on the
     * bisector of a corner, at an arc centre, or near a self-crossing. Empty when the projection is unique. When not
     * empty, [stationM] is the lowest station and station/offset does not identify a single location on the alignment.
     */
    public val alternativeStationsM: List<Double>,
) {
    public val isUnique: Boolean get() = alternativeStationsM.isEmpty()
}

/**
 * A horizontal alignment made of connected [HorizontalElement]s, suitable for LandXML-style line and curve sequences.
 * Spirals are not yet supported (see the forward development report for the transition-curve design).
 *
 * Continuity is checked, not enforced: [discontinuities] lists joints whose position gap exceeds [gapToleranceM] or
 * whose bearing changes by more than [deflectionToleranceDeg]. Stationing continues across a gap by element length.
 */
public class HorizontalAlignment(
    elements: List<HorizontalElement>,
    public val startStationM: Double = 0.0,
    public val gapToleranceM: Double = 1e-4,
    public val deflectionToleranceDeg: Double = 1e-4,
) {
    public val elements: List<HorizontalElement> = java.util.Collections.unmodifiableList(ArrayList(elements))
    private val cumulative: DoubleArray
    public val discontinuities: List<AlignmentDiscontinuity>

    init {
        require(elements.isNotEmpty()) { "An alignment needs at least one element" }
        require(startStationM.isFinite() && gapToleranceM >= 0.0 && deflectionToleranceDeg >= 0.0)
        cumulative = DoubleArray(elements.size + 1)
        for (i in elements.indices) cumulative[i + 1] = cumulative[i] + elements[i].lengthM
        val found = ArrayList<AlignmentDiscontinuity>()
        for (i in 0 until elements.size - 1) {
            val a = elements[i].end; val b = elements[i + 1].start
            val gap = hypot(b.eastM - a.eastM, b.northM - a.northM)
            var d = (b.bearingDeg - a.bearingDeg) % 360.0
            if (d > 180.0) d -= 360.0 else if (d <= -180.0) d += 360.0
            if (gap > gapToleranceM || abs(d) > deflectionToleranceDeg) found.add(AlignmentDiscontinuity(i, gap, d))
        }
        discontinuities = java.util.Collections.unmodifiableList(found)
    }

    public val lengthM: Double get() = cumulative.last()
    public val endStationM: Double get() = startStationM + lengthM
    public val isContinuous: Boolean get() = discontinuities.isEmpty()

    /** Position, bearing and curvature at [stationM] with [offsetM] (right positive). Stations outside extend the end tangents. */
    public fun pointAt(stationM: Double, offsetM: Double = 0.0): AlignmentPoint {
        require(stationM.isFinite() && offsetM.isFinite()) { "Station and offset must be finite" }
        val s = stationM - startStationM
        if (s < 0.0) return tangentExtension(elements.first().start, s, offsetM)
        if (s > lengthM) return tangentExtension(elements.last().end, s - lengthM, offsetM)
        var i = cumulative.indexOfLast { it <= s }.coerceIn(0, elements.size - 1)
        if (i == elements.size) i--
        return elements[i].pointAt(s - cumulative[i], offsetM)
    }

    /**
     * Station and offset of a point. The nearest element wins; before the start or after the end, the end tangent is
     * extended. Candidates within [ambiguityToleranceM] of the nearest distance at a materially different station
     * (more than 10 × the tolerance apart) are reported in [AlignmentStationOffset.alternativeStationsM].
     */
    public fun stationOffset(eastM: Double, northM: Double, ambiguityToleranceM: Double = 1e-6): AlignmentStationOffset {
        require(eastM.isFinite() && northM.isFinite()) { "Coordinates must be finite" }
        require(ambiguityToleranceM.isFinite() && ambiguityToleranceM >= 0.0)
        class Cand(val station: Double, val offset: Double, val dist: Double, val index: Int, val before: Boolean, val after: Boolean, val degenerate: Boolean)
        val cands = ArrayList<Cand>()
        elements.forEachIndexed { i, el ->
            val p = el.project(eastM, northM)
            cands.add(Cand(startStationM + cumulative[i] + p.along, p.offset, p.distance, i, false, false, p.degenerate))
        }
        // End-tangent extensions as half-lines.
        val first = elements.first().start; val last = elements.last().end
        extension(first, eastM, northM)?.let { (a, o) -> if (a < 0) cands.add(Cand(startStationM + a, o, abs(o), 0, true, false, false)) }
        extension(last, eastM, northM)?.let { (a, o) -> if (a > 0) cands.add(Cand(endStationM + a, o, abs(o), elements.size - 1, false, true, false)) }
        val best = cands.minWith(compareBy<Cand> { it.dist }.thenBy { it.station })
        val alternatives = cands.asSequence()
            .filter { it !== best && it.dist - best.dist <= ambiguityToleranceM && abs(it.station - best.station) > 10 * ambiguityToleranceM }
            .map { it.station }.distinct().sorted().toMutableList()
        if (best.degenerate) alternatives.add(best.station + elements[best.index].lengthM)   // arc centre: whole arc equidistant
        // A clamped (non-interior) projection at a corner is the vertex itself; its offset is the signed distance.
        val offset = if (abs(abs(best.offset) - best.dist) <= 1e-9 * (1 + best.dist)) best.offset else (if (best.offset < 0) -best.dist else best.dist)
        return AlignmentStationOffset(best.station, offset, best.dist, best.index, best.before, best.after, alternatives.sorted())
    }

    private fun tangentExtension(at: AlignmentPoint, along: Double, offset: Double): AlignmentPoint {
        val b = Math.toRadians(at.bearingDeg)
        val ue = sin(b); val un = cos(b)
        return AlignmentPoint(at.eastM + ue * along + un * offset, at.northM + un * along - ue * offset, at.bearingDeg, 0.0)
    }

    private fun extension(at: AlignmentPoint, e: Double, n: Double): Pair<Double, Double>? {
        val b = Math.toRadians(at.bearingDeg)
        val ue = sin(b); val un = cos(b)
        val de = e - at.eastM; val dn = n - at.northM
        return (de * ue + dn * un) to (de * un - dn * ue)
    }

    public companion object {
        /** The same geometry as a [PolylineAlignment] given by its vertices, as line elements. */
        public fun fromVertices(vertices: List<SurveyPoint2D>, startStationM: Double = 0.0): HorizontalAlignment {
            require(vertices.size >= 2) { "At least two vertices" }
            return HorizontalAlignment(vertices.zipWithNext { a, b -> HorizontalElement.Line(a.eastM, a.northM, b.eastM, b.northM) },
                startStationM, deflectionToleranceDeg = 360.0)
        }
    }
}
