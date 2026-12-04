package io.github.pennstatecs.geokit.survey

import kotlin.math.abs

/**
 * A vertical point of intersection (PVI): where two constant grades meet, at [stationM] and [elevationM], with a
 * symmetric parabolic vertical curve of horizontal length [curveLengthM] centred on it (0 for an angle point).
 */
public class Pvi(public val stationM: Double, public val elevationM: Double, public val curveLengthM: Double = 0.0) {
    init {
        require(stationM.isFinite() && elevationM.isFinite()) { "Station and elevation must be finite" }
        require(curveLengthM.isFinite() && curveLengthM >= 0.0) { "Curve length must be finite and non-negative" }
    }
}

/** Shape of a vertical curve. */
public enum class VerticalCurveKind {
    /** Grade decreases (g₂ < g₁): convex, a high point may occur. */
    CREST,
    /** Grade increases (g₂ > g₁): concave, a low point may occur. */
    SAG,
    /** No grade change. */
    NONE,
}

/** A vertical curve's geometry and its turning point, if the turning point lies on the curve. */
public class VerticalCurve internal constructor(
    public val pviIndex: Int,
    public val bvcStationM: Double,
    public val evcStationM: Double,
    public val gradeIn: Double,
    public val gradeOut: Double,
    public val kind: VerticalCurveKind,
    /** Station of zero grade (high point on a crest, low point on a sag), or null when it lies off the curve. */
    public val turningStationM: Double?,
    public val turningElevationM: Double?,
) {
    /** Rate of vertical curvature K = L / |A| in metres per percent of grade change; null when A = 0. */
    public val kValue: Double? get() = (gradeOut - gradeIn).let { a -> if (a == 0.0) null else (evcStationM - bvcStationM) / abs(a * 100) }
}

/**
 * A vertical alignment (profile): constant grades between PVIs, with symmetric parabolic vertical curves.
 *
 * Conventions: stations and elevations in metres; grades as ratios (rise / run, 0.02 = 2 %), positive uphill in the
 * direction of increasing station. On a curve from BVC at distance x (0 ≤ x ≤ L):
 * elevation = E_BVC + g₁·x + (g₂ − g₁)·x² / (2L), grade = g₁ + (g₂ − g₁)·x / L. This is the standard highway
 * (AASHTO) equal-tangent parabola. The vertical datum of the elevations is the caller's and must be stated with them.
 *
 * Stations must strictly increase; the first and last PVIs cannot carry curves; curves may touch but not overlap.
 * Outside the first and last PVIs the end grades are NOT extended: [elevationAt] rejects such stations.
 */
public class VerticalProfile(pvis: List<Pvi>) {
    public val pvis: List<Pvi> = java.util.Collections.unmodifiableList(ArrayList(pvis))
    private val grades: DoubleArray
    public val curves: List<VerticalCurve>

    init {
        require(pvis.size >= 2) { "A profile needs at least two PVIs" }
        for (i in 1 until pvis.size) require(pvis[i].stationM > pvis[i - 1].stationM) { "PVI stations must strictly increase (index $i)" }
        require(pvis.first().curveLengthM == 0.0 && pvis.last().curveLengthM == 0.0) { "End PVIs cannot carry vertical curves" }
        grades = DoubleArray(pvis.size - 1) { (pvis[it + 1].elevationM - pvis[it].elevationM) / (pvis[it + 1].stationM - pvis[it].stationM) }
        for (i in 1 until pvis.size) {
            val prevEnd = pvis[i - 1].stationM + pvis[i - 1].curveLengthM / 2
            val thisStart = pvis[i].stationM - pvis[i].curveLengthM / 2
            require(thisStart >= prevEnd - 1e-9 * (1 + abs(prevEnd))) { "Vertical curves at PVIs ${i - 1} and $i overlap" }
        }
        curves = java.util.Collections.unmodifiableList((1 until pvis.size - 1).filter { pvis[it].curveLengthM > 0.0 }.map { i ->
            val p = pvis[i]; val l = p.curveLengthM
            val g1 = grades[i - 1]; val g2 = grades[i]
            val bvc = p.stationM - l / 2
            val kind = if (g2 < g1) VerticalCurveKind.CREST else if (g2 > g1) VerticalCurveKind.SAG else VerticalCurveKind.NONE
            val xTurn = if (g2 != g1) -g1 * l / (g2 - g1) else Double.NaN
            val onCurve = xTurn in 0.0..l
            val eBvc = p.elevationM - g1 * l / 2
            VerticalCurve(i, bvc, bvc + l, g1, g2, kind,
                if (onCurve) bvc + xTurn else null,
                if (onCurve) eBvc + g1 * xTurn + (g2 - g1) * xTurn * xTurn / (2 * l) else null)
        })
    }

    public val startStationM: Double get() = pvis.first().stationM
    public val endStationM: Double get() = pvis.last().stationM

    /** Design elevation at [stationM]. */
    public fun elevationAt(stationM: Double): Double = evaluate(stationM).first

    /** Design grade (ratio) at [stationM]; at an angle point (no curve) the outgoing grade is returned. */
    public fun gradeAt(stationM: Double): Double = evaluate(stationM).second

    /** Observed minus design elevation at [stationM] (positive: observed above design). */
    public fun deviation(stationM: Double, observedElevationM: Double): Double {
        require(observedElevationM.isFinite()) { "Observed elevation must be finite" }
        return observedElevationM - elevationAt(stationM)
    }

    /** Highest and lowest design elevations over the whole profile, as (station, elevation) pairs. */
    public fun extremes(): Pair<Pair<Double, Double>, Pair<Double, Double>> {
        val candidates = pvis.filter { it.curveLengthM == 0.0 }.map { it.stationM to it.elevationM } +
            curves.flatMap { c -> listOfNotNull(c.bvcStationM to elevationAt(c.bvcStationM), c.evcStationM to elevationAt(c.evcStationM),
                c.turningStationM?.let { it to c.turningElevationM!! }) }
        return candidates.maxBy { it.second } to candidates.minBy { it.second }
    }

    private fun evaluate(stationM: Double): Pair<Double, Double> {
        require(stationM.isFinite()) { "Station must be finite" }
        require(stationM >= startStationM && stationM <= endStationM) { "Station $stationM is outside the profile" }
        for (c in curves) {
            if (stationM >= c.bvcStationM && stationM <= c.evcStationM) {
                val p = pvis[c.pviIndex]; val l = p.curveLengthM
                val x = stationM - c.bvcStationM
                val eBvc = p.elevationM - c.gradeIn * l / 2
                return (eBvc + c.gradeIn * x + (c.gradeOut - c.gradeIn) * x * x / (2 * l)) to (c.gradeIn + (c.gradeOut - c.gradeIn) * x / l)
            }
        }
        var i = pvis.indexOfLast { it.stationM <= stationM }.coerceAtMost(pvis.size - 2)
        if (i < 0) i = 0
        val g = grades[i]
        return (pvis[i].elevationM + g * (stationM - pvis[i].stationM)) to g
    }
}
