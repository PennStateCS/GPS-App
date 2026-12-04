package io.github.pennstatecs.geokit.survey

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Station and offset of a point relative to an alignment.
 *
 * - [stationM] is distance along the alignment from its first vertex plus the start station, in metres.
 * - [offsetM] is the perpendicular distance, positive to the RIGHT of the direction of increasing station (the
 *   common highway and survey convention), negative to the left.
 * - [segmentIndex] is the segment the point projects onto (segment i joins vertex i and i + 1).
 * - [beyondStart] / [beyondEnd] are true when the point projects before the first or after the last vertex; the
 *   station is then extrapolated along that end segment and the offset is measured from its extension.
 * - [bearingDeg] is the grid bearing (clockwise from grid north, 0–360°) of the segment at the projection.
 */
public class StationOffset internal constructor(
    public val stationM: Double,
    public val offsetM: Double,
    public val segmentIndex: Int,
    public val beyondStart: Boolean,
    public val beyondEnd: Boolean,
    public val bearingDeg: Double,
)

/**
 * A horizontal polyline alignment in a projected (east, north) grid, in metres. Distances are grid distances; apply a
 * grid-to-ground scale factor separately when ground stations are required. Curves are represented by their
 * chorded vertices: this class does not model circular arcs or spirals, so stations along a chorded curve are chord
 * sums, slightly shorter than the arc length.
 *
 * This class returns a single nearest projection and does not report ambiguity (inside corners, self-crossings), and
 * [stationOffset] and [pointAt] are inverses only away from such places. [HorizontalAlignment] supports arcs and reports
 * equally close alternative stations; prefer it for new code.
 */
public class PolylineAlignment(vertices: List<SurveyPoint2D>, public val startStationM: Double = 0.0) {
    private val e = DoubleArray(vertices.size) { vertices[it].eastM }
    private val n = DoubleArray(vertices.size) { vertices[it].northM }
    private val cumulative: DoubleArray

    init {
        require(vertices.size >= 2) { "An alignment needs at least two vertices" }
        require(startStationM.isFinite()) { "Start station must be finite" }
        cumulative = DoubleArray(vertices.size)
        for (i in 1 until vertices.size) {
            val len = hypot(e[i] - e[i - 1], n[i] - n[i - 1])
            require(len > 0.0) { "Consecutive vertices ${i - 1} and $i coincide" }
            cumulative[i] = cumulative[i - 1] + len
        }
    }

    /** Total grid length in metres. */
    public val lengthM: Double get() = cumulative.last()
    public val endStationM: Double get() = startStationM + lengthM

    /**
     * Station and offset of ([eastM], [northM]). The nearest segment wins; at an outside corner where the point lies
     * beyond both adjacent segments, the shared vertex is nearest and its station is returned with the offset
     * measured perpendicular to the earlier segment's direction (signed by side) and the distance to the vertex.
     * Ties are resolved to the lower station.
     */
    public fun stationOffset(eastM: Double, northM: Double): StationOffset {
        require(eastM.isFinite() && northM.isFinite()) { "Coordinates must be finite" }
        var best = Double.POSITIVE_INFINITY
        var result: StationOffset? = null
        val last = e.size - 2
        for (i in 0..last) {
            val de = e[i + 1] - e[i]; val dn = n[i + 1] - n[i]
            val len = cumulative[i + 1] - cumulative[i]
            // Coordinates relative to the segment start keep precision for large grid values.
            val pe = eastM - e[i]; val pn = northM - n[i]
            val along = (pe * de + pn * dn) / len
            // Right of travel: cross product sign of (direction × point) is negative for points on the right.
            val side = (de * pn - dn * pe) / len
            val clamped = along.coerceIn(if (i == 0) Double.NEGATIVE_INFINITY else 0.0, if (i == last) Double.POSITIVE_INFINITY else len)
            val dist = hypot(along - clamped, side)
            if (dist < best) {
                best = dist
                val offset = if (along == clamped) -side else -side.sign() * dist
                result = StationOffset(
                    stationM = startStationM + cumulative[i] + clamped,
                    offsetM = offset,
                    segmentIndex = i,
                    beyondStart = i == 0 && along < 0.0,
                    beyondEnd = i == last && along > len,
                    bearingDeg = bearing(de, dn),
                )
            }
        }
        return result!!
    }

    /** Grid point at [stationM] and [offsetM] (positive right); stations outside the alignment extrapolate the end segments. */
    public fun pointAt(stationM: Double, offsetM: Double = 0.0): SurveyPoint2D {
        require(stationM.isFinite() && offsetM.isFinite()) { "Station and offset must be finite" }
        val s = stationM - startStationM
        val i = cumulative.indexOfLast { it <= s }.coerceIn(0, e.size - 2)
        val len = cumulative[i + 1] - cumulative[i]
        val ue = (e[i + 1] - e[i]) / len; val un = (n[i + 1] - n[i]) / len
        val t = s - cumulative[i]
        // Right-hand normal of (ue, un) in an east-north frame is (un, −ue).
        return SurveyPoint2D(e[i] + ue * t + un * offsetM, n[i] + un * t - ue * offsetM)
    }

    private fun Double.sign(): Double = if (this < 0) -1.0 else 1.0

    private fun bearing(de: Double, dn: Double): Double {
        val b = Math.toDegrees(atan2(de, dn))
        return if (b < 0) b + 360.0 else b
    }
}
