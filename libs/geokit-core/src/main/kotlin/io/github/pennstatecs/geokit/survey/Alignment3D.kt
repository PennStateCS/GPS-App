package io.github.pennstatecs.geokit.survey

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/** A point on a 3D alignment. */
public class Alignment3DPoint internal constructor(
    public val stationM: Double,
    public val eastM: Double,
    public val northM: Double,
    public val elevationM: Double,
    /** Grid bearing of the horizontal tangent, degrees clockwise from north. */
    public val bearingDeg: Double,
    /** Profile grade (rise / run) at the station. */
    public val grade: Double,
    /** Signed horizontal curvature, 1/m (+ left). */
    public val curvature: Double,
) {
    /** Unit 3D tangent (east, north, up). */
    public fun tangent(): DoubleArray {
        val b = Math.toRadians(bearingDeg); val n = sqrt(1 + grade * grade)
        return doubleArrayOf(sin(b) / n, cos(b) / n, grade / n)
    }
}

/**
 * A surveyed point located against a 3D alignment: horizontal station and offset, and the design elevation there
 * (null when the station is outside the profile, which is not an error).
 */
public class Alignment3DLocation internal constructor(
    public val stationM: Double,
    public val offsetM: Double,
    public val designElevationM: Double?,
    /** Point elevation minus design elevation (positive: the point is above design, so cut is needed to reach grade). */
    public val verticalDifferenceM: Double?,
    public val beyondStart: Boolean,
    public val beyondEnd: Boolean,
    /** Other stations within the ambiguity tolerance (the point is equidistant from several parts of the alignment). */
    public val alternativeStationsM: List<Double>,
)

/**
 * A road or utility centreline in three dimensions: a [HorizontalAlignment] (lines, arcs, clothoid spirals) and a
 * [VerticalProfile] over the same stations. Stations are horizontal (plan) distances, the survey convention; 3D length is
 * longer by the grade ([length3dM]).
 *
 * The profile must lie within the horizontal alignment's station range (within 1 mm); the 3D alignment is defined
 * where both are, [startStationM]..[endStationM].
 */
public class Alignment3D(public val horizontal: HorizontalAlignment, public val profile: VerticalProfile) {
    public val startStationM: Double = maxOf(horizontal.startStationM, profile.startStationM)
    public val endStationM: Double = minOf(horizontal.endStationM, profile.endStationM)

    init {
        require(profile.startStationM >= horizontal.startStationM - 1e-3 && profile.endStationM <= horizontal.endStationM + 1e-3) {
            "Profile stations ${profile.startStationM}..${profile.endStationM} are outside the horizontal alignment " +
                "${horizontal.startStationM}..${horizontal.endStationM}"
        }
        require(endStationM > startStationM) { "Horizontal alignment and profile do not overlap" }
    }

    /**
     * Point at [stationM], [offsetM] to the right. The offset point's elevation is the centreline elevation plus
     * [crossSlope] × offset (crossSlope is rise per metre to the right; a 2 % fall to the right is −0.02).
     */
    public fun pointAt(stationM: Double, offsetM: Double = 0.0, crossSlope: Double = 0.0): Alignment3DPoint {
        require(stationM.isFinite() && offsetM.isFinite() && crossSlope.isFinite()) { "Values must be finite" }
        require(stationM >= startStationM - 1e-9 && stationM <= endStationM + 1e-9) { "Station $stationM is outside $startStationM..$endStationM" }
        val s = stationM.coerceIn(startStationM, endStationM)
        val h = horizontal.pointAt(s, offsetM)
        return Alignment3DPoint(s, h.eastM, h.northM, profile.elevationAt(s) + crossSlope * offsetM, h.bearingDeg, profile.gradeAt(s), h.curvature)
    }

    /** Locate a surveyed point (east, north, elevation). */
    public fun locate(eastM: Double, northM: Double, elevationM: Double, ambiguityToleranceM: Double = 1e-6): Alignment3DLocation {
        require(elevationM.isFinite()) { "Elevation must be finite" }
        val so = horizontal.stationOffset(eastM, northM, ambiguityToleranceM)
        val inProfile = so.stationM >= profile.startStationM && so.stationM <= profile.endStationM && !so.beyondStart && !so.beyondEnd
        val design = if (inProfile) profile.elevationAt(so.stationM) else null
        return Alignment3DLocation(so.stationM, so.offsetM, design, design?.let { elevationM - it }, so.beyondStart, so.beyondEnd, so.alternativeStationsM)
    }

    /**
     * 3D length over [from]..[to] (default: the whole alignment): ∫√(1 + g²) ds, exact for the piecewise-linear grade of
     * tangents and parabolic vertical curves.
     */
    public fun length3dM(from: Double = startStationM, to: Double = endStationM): Double {
        require(from >= startStationM && to <= endStationM && from <= to) { "Range outside the alignment" }
        val breaks = (profileBreaks().filter { it > from && it < to } + listOf(from, to)).sorted()
        var total = 0.0
        for (i in 0 until breaks.size - 1) {
            val a = breaks[i]; val b = breaks[i + 1]; if (b <= a) continue
            val g0 = profile.gradeAt(a + (b - a) * 1e-12); val g1 = profile.gradeAt(b - (b - a) * 1e-12)
            total += if (abs(g1 - g0) < 1e-15) (b - a) * sqrt(1 + g0 * g0)
            else (b - a) / (g1 - g0) * (prim(g1) - prim(g0))
        }
        return total
    }

    /** ∫√(1 + g²) dg = ½(g√(1 + g²) + asinh g). */
    private fun prim(g: Double) = 0.5 * (g * sqrt(1 + g * g) + ln(g + sqrt(1 + g * g)))

    /** Stations where the geometry changes: horizontal element ends, BVC/EVC, PVIs, within the alignment. */
    public fun breakStationsM(): List<Double> {
        val h = ArrayList<Double>(); var s = horizontal.startStationM
        h += s; for (e in horizontal.elements) { s += e.lengthM; h += s }
        return (h + profileBreaks()).filter { it >= startStationM && it <= endStationM }.plus(listOf(startStationM, endStationM))
            .sorted().fold(ArrayList<Double>()) { acc, v -> if (acc.isEmpty() || v - acc.last() > 1e-9) acc.add(v); acc }
    }

    private fun profileBreaks(): List<Double> = profile.pvis.map { it.stationM } + profile.curves.flatMap { listOf(it.bvcStationM, it.evcStationM) }

    /**
     * Points at every break station and in between at most [maxSpacingM] apart; with [chordToleranceM], spacing within
     * each interval is also small enough that a chord departs from the horizontal curve by at most that much
     * (sagitta s²|κ|/8, using the largest |κ| at the interval ends, which bounds it for lines, arcs and spirals).
     */
    public fun sample(maxSpacingM: Double, chordToleranceM: Double? = null): List<Alignment3DPoint> {
        require(maxSpacingM.isFinite() && maxSpacingM > 0) { "Spacing must be positive" }
        require(chordToleranceM == null || (chordToleranceM.isFinite() && chordToleranceM > 0)) { "Chord tolerance must be positive" }
        val breaks = breakStationsM()
        val out = ArrayList<Alignment3DPoint>()
        for (i in 0 until breaks.size - 1) {
            val a = breaks[i]; val b = breaks[i + 1]
            var spacing = maxSpacingM
            if (chordToleranceM != null) {
                val k = maxOf(abs(horizontal.pointAt(a + (b - a) * 1e-9).curvature), abs(horizontal.pointAt(b - (b - a) * 1e-9).curvature))
                if (k > 0) spacing = minOf(spacing, sqrt(8 * chordToleranceM / k))
            }
            val n = maxOf(1, ceil((b - a) / spacing - 1e-12).toInt())
            for (j in 0 until n) out += pointAt(a + (b - a) * j / n)
        }
        out += pointAt(breaks.last())
        return out
    }
}
