package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.survey.Alignment3D
import kotlin.math.abs

/**
 * A design cross-section template: break points (offset to the right of the centreline, rise above the profile grade
 * line), strictly increasing in offset, plus the side slopes used to daylight from the outer points to the ground.
 * Slopes are horizontal run per unit rise (2.0 is 2H:1V). Super-elevation and widening are the caller's choice of
 * template per station; this class holds one.
 */
public class SectionTemplate(
    offsetsM: DoubleArray,
    risesM: DoubleArray,
    public val cutSlopeRun: Double,
    public val fillSlopeRun: Double,
    /** Furthest a side slope is searched outward from the template edge before the section is marked as not daylighting. */
    public val maxDaylightWidthM: Double,
) {
    private val o = offsetsM.copyOf(); private val r = risesM.copyOf()
    init {
        require(o.size == r.size && o.size >= 2) { "A template needs at least two points, with one rise per offset" }
        require(o.all(Double::isFinite) && r.all(Double::isFinite)) { "Template values must be finite" }
        for (i in 1 until o.size) require(o[i] > o[i - 1]) { "Template offsets must strictly increase" }
        require(cutSlopeRun.isFinite() && cutSlopeRun > 0 && fillSlopeRun.isFinite() && fillSlopeRun > 0) { "Side slopes must be positive" }
        require(maxDaylightWidthM.isFinite() && maxDaylightWidthM > 0) { "Daylight width must be positive" }
    }
    public fun offsetsM(): DoubleArray = o.copyOf()
    public fun risesM(): DoubleArray = r.copyOf()

    public companion object {
        /** A crowned road: [halfWidthM] each side at [crossSlope] (negative falls away from the crown). */
        public fun crowned(halfWidthM: Double, crossSlope: Double, cutSlopeRun: Double, fillSlopeRun: Double, maxDaylightWidthM: Double): SectionTemplate =
            SectionTemplate(doubleArrayOf(-halfWidthM, 0.0, halfWidthM), doubleArrayOf(halfWidthM * crossSlope, 0.0, halfWidthM * crossSlope),
                cutSlopeRun, fillSlopeRun, maxDaylightWidthM)
    }
}

public enum class CorridorSectionIssue {
    /** The terrain does not cover the whole section line (a hole or the edge of the surface). */
    GROUND_GAP,
    /** The terrain is not single-valued along the section (overhang, fold, vertical face or stacked surfaces). */
    GROUND_AMBIGUOUS,
    NO_DAYLIGHT_LEFT,
    NO_DAYLIGHT_RIGHT,
    /**
     * The section swath reaches or crosses the centre of curvature on the inside of the curve: 1 + κ·o ≤ 0 for some
     * offset o in it (κ positive left, o positive right). Normal lines there meet or reverse, so the offset mapping is
     * singular and areas and the Pappus factor have no meaning. The section is incomplete.
     */
    OFFSET_BEYOND_RADIUS,
}

/** A piecewise-linear line across a section: offsets (right positive, increasing) and elevations. */
public class SectionLine internal constructor(offsets: DoubleArray, elevations: DoubleArray) {
    private val o = offsets; private val z = elevations
    public val size: Int get() = o.size
    public fun offsetsM(): DoubleArray = o.copyOf()
    public fun elevationsM(): DoubleArray = z.copyOf()
    /** Elevation at [offsetM] by linear interpolation; null outside the line. */
    public fun elevationAt(offsetM: Double): Double? {
        if (o.isEmpty() || offsetM < o[0] || offsetM > o[o.size - 1]) return null
        var i = java.util.Arrays.binarySearch(o, offsetM)
        if (i >= 0) return z[i]
        i = -i - 1
        val f = (offsetM - o[i - 1]) / (o[i] - o[i - 1])
        return z[i - 1] + f * (z[i] - z[i - 1])
    }
    internal fun offsetAt(i: Int) = o[i]
    internal fun elevationAtIndex(i: Int) = z[i]
}

/**
 * One corridor cross-section. Areas are in the vertical section plane (offset × elevation), with ground above design
 * counted as cut. They and the centroids are null unless the section is complete (no [issues]); the ground and design
 * lines are returned for inspection either way (the design line without the missing daylight side).
 */
public class CorridorSection internal constructor(
    public val stationM: Double,
    public val centreEastM: Double,
    public val centreNorthM: Double,
    public val gradeElevationM: Double,
    /** Horizontal curvature at the station, 1/m, positive turning left (as [Alignment3D]). */
    public val curvature: Double,
    public val ground: SectionLine?,
    public val design: SectionLine,
    issues: Set<CorridorSectionIssue>,
    public val cutAreaM2: Double?,
    public val fillAreaM2: Double?,
    /** Offset of the cut area's centroid (right positive); null when there is no cut. */
    public val cutCentroidOffsetM: Double?,
    public val fillCentroidOffsetM: Double?,
) {
    public val issues: Set<CorridorSectionIssue> = java.util.Collections.unmodifiableSet(java.util.EnumSet.noneOf(CorridorSectionIssue::class.java).apply { addAll(issues) })
    public val isComplete: Boolean get() = issues.isEmpty()
}

/** Corridor earthwork between consecutive complete sections. Intervals touching an incomplete section are skipped and counted. */
public class CorridorVolumes internal constructor(
    /** Average-end-area volumes. */
    public val cutM3: Double,
    public val fillM3: Double,
    /**
     * Volumes with the curvature (Pappus) correction: each area is weighted by (1 + κ·x̄), the ratio of its centroid's
     * path length to the centreline's, before averaging. Equal to the plain volumes on tangents.
     */
    public val curvatureCorrectedCutM3: Double,
    public val curvatureCorrectedFillM3: Double,
    public val intervals: Int,
    public val skippedIntervals: Int,
)

/**
 * Corridor cross-sections and earthwork along a 3D alignment over a TIN.
 *
 * Each section is cut in the vertical plane normal to the alignment at the station ([TerrainSections.crossSection], exact
 * for the TIN). The template is placed on the profile grade line, and each edge daylights with the cut slope when the
 * ground at the edge is above it and with the fill slope otherwise, to the first intersection with the ground. Cut and
 * fill areas are integrated exactly between the two piecewise-linear lines, split at their crossings.
 *
 * Volumes use the average-end-area rule, which differs from the prismoidal formula by ΔS/3·(A₁ + A₂ − 2Aₘ) (Aₘ the
 * mid-section area): exact when area varies linearly, an overestimate for pyramid-like transitions. Sections closer
 * together reduce the difference. A swath that reaches the centre of curvature on the inside of a curve
 * (half-width ≥ radius) is reported as [CorridorSectionIssue.OFFSET_BEYOND_RADIUS]; the check uses the curvature at the
 * station, so on a spiral a swath close to the radius can still overlap a neighbouring section's.
 */
public object Corridor {
    public fun section(
        alignment: Alignment3D,
        terrain: TriangleMesh,
        template: SectionTemplate,
        stationM: Double,
        toleranceM: Double = 1e-9,
        maxSegments: Int = 100_000,
    ): CorridorSection {
        val to = template.offsetsM(); val tr = template.risesM()
        val half = maxOf(abs(to.first()), abs(to.last())) + template.maxDaylightWidthM
        val c = alignment.pointAt(stationM)
        val left = alignment.horizontal.pointAt(c.stationM, -half); val right = alignment.horizontal.pointAt(c.stationM, half)
        val cs = TerrainSections.crossSection(terrain, left.eastM, left.northM, right.eastM, right.northM, toleranceM, maxSegments)
        val issues = java.util.EnumSet.noneOf(CorridorSectionIssue::class.java)
        // 1 + κ·o is linear in o, so its minimum over [−half, half] is at an end.
        if (1 - abs(c.curvature) * half <= 0.0) issues += CorridorSectionIssue.OFFSET_BEYOND_RADIUS
        val ground = groundLine(cs, half, 2 * half, toleranceM.coerceAtLeast(1e-9), issues)

        val zg = c.elevationM
        val tOff = to.toMutableList(); val tZ = tr.map { zg + it }.toMutableList()
        if (ground != null) {
            val l = daylight(ground, to.first(), zg + tr.first(), -1.0, template)
            val r = daylight(ground, to.last(), zg + tr.last(), 1.0, template)
            if (l == null) issues += CorridorSectionIssue.NO_DAYLIGHT_LEFT else if (l.first < to.first()) { tOff.add(0, l.first); tZ.add(0, l.second) }
            if (r == null) issues += CorridorSectionIssue.NO_DAYLIGHT_RIGHT else if (r.first > to.last()) { tOff.add(r.first); tZ.add(r.second) }
        }
        val design = SectionLine(tOff.toDoubleArray(), tZ.toDoubleArray())
        if (ground == null || issues.isNotEmpty())
            return CorridorSection(c.stationM, c.eastM, c.northM, zg, c.curvature, ground, design, issues, null, null, null, null)
        val a = areas(ground, design)
        return CorridorSection(c.stationM, c.eastM, c.northM, zg, c.curvature, ground, design, issues,
            a[0], a[1], if (a[0] > 0) a[2] / a[0] else null, if (a[1] > 0) a[3] / a[1] else null)
    }

    /** Sections at [spacingM] from the start (always including the end station and the alignment's break stations). */
    public fun sections(alignment: Alignment3D, terrain: TriangleMesh, template: SectionTemplate, spacingM: Double, toleranceM: Double = 1e-9): List<CorridorSection> {
        require(spacingM.isFinite() && spacingM > 0) { "Spacing must be positive" }
        val s0 = alignment.startStationM; val s1 = alignment.endStationM
        val st = sortedSetOf(s0, s1)
        var k = 1L
        while (s0 + k * spacingM < s1) { st += s0 + k * spacingM; k++ }
        alignment.breakStationsM().filter { it > s0 && it < s1 }.forEach { st += it }
        return st.map { section(alignment, terrain, template, it, toleranceM) }
    }

    public fun volumes(sections: List<CorridorSection>): CorridorVolumes {
        var cut = 0.0; var fill = 0.0; var cutC = 0.0; var fillC = 0.0; var n = 0; var skipped = 0
        for (i in 1 until sections.size) {
            val a = sections[i - 1]; val b = sections[i]
            require(b.stationM > a.stationM) { "Sections must be in increasing station order" }
            if (!a.isComplete || !b.isComplete) { skipped++; continue }
            val ds = b.stationM - a.stationM
            cut += ds * (a.cutAreaM2!! + b.cutAreaM2!!) / 2; fill += ds * (a.fillAreaM2!! + b.fillAreaM2!!) / 2
            fun w(s: CorridorSection, area: Double, x: Double?) = area * (1 + s.curvature * (x ?: 0.0))
            cutC += ds * (w(a, a.cutAreaM2, a.cutCentroidOffsetM) + w(b, b.cutAreaM2, b.cutCentroidOffsetM)) / 2
            fillC += ds * (w(a, a.fillAreaM2, a.fillCentroidOffsetM) + w(b, b.fillAreaM2, b.fillCentroidOffsetM)) / 2
            n++
        }
        // Curvature is positive LEFT and offsets positive RIGHT: a centroid right of a left-turning centreline is on the
        // outside of the curve and travels further, so the factor is 1 + κ·x̄.
        return CorridorVolumes(cut, fill, cutC, fillC, n, skipped)
    }

    /** Single-valued ground from section segments (baseline stations 0..length map to offsets −half..half). */
    private fun groundLine(cs: TerrainCrossSection, half: Double, length: Double, tol: Double, issues: MutableSet<CorridorSectionIssue>): SectionLine? {
        val segs = cs.segments
        if (segs.isEmpty()) { issues += CorridorSectionIssue.GROUND_GAP; return null }
        val o = ArrayList<Double>(); val z = ArrayList<Double>()
        if (segs.first().startStationM > tol) issues += CorridorSectionIssue.GROUND_GAP
        for (s in segs) {
            if (s.endStationM - s.startStationM <= tol) {
                // Zero-length pieces: a vertical face (ambiguous) or a vertex touch (harmless if it matches the line).
                if (abs(s.endElevationM - s.startElevationM) > tol) issues += CorridorSectionIssue.GROUND_AMBIGUOUS
                continue
            }
            if (o.isEmpty()) { o += s.startStationM - half; z += s.startElevationM; o += s.endStationM - half; z += s.endElevationM; continue }
            val lastO = o.last() + half
            when {
                s.startStationM > lastO + tol -> { issues += CorridorSectionIssue.GROUND_GAP; o += s.startStationM - half; z += s.startElevationM }
                s.startStationM < lastO - tol -> { issues += CorridorSectionIssue.GROUND_AMBIGUOUS; continue }
                abs(s.startElevationM - z.last()) > 1e3 * tol + 1e-9 -> { issues += CorridorSectionIssue.GROUND_AMBIGUOUS; continue }
            }
            o += s.endStationM - half; z += s.endElevationM
        }
        if (o.isEmpty()) { issues += CorridorSectionIssue.GROUND_GAP; return null }
        if (o.last() + half < length - tol) issues += CorridorSectionIssue.GROUND_GAP
        // Drop exact duplicates so offsets strictly increase.
        val oo = ArrayList<Double>(); val zz = ArrayList<Double>()
        for (i in o.indices) if (oo.isEmpty() || o[i] > oo.last()) { oo += o[i]; zz += z[i] }
        return SectionLine(oo.toDoubleArray(), zz.toDoubleArray())
    }

    /** First ground intersection of the side slope from (edge, zEdge) going in direction [dir] (−1 left, +1 right). */
    private fun daylight(g: SectionLine, edge: Double, zEdge: Double, dir: Double, t: SectionTemplate): Pair<Double, Double>? {
        val zGround = g.elevationAt(edge) ?: return null
        if (zGround == zEdge) return edge to zEdge
        val cut = zGround > zEdge
        val k = if (cut) 1.0 / t.cutSlopeRun else -1.0 / t.fillSlopeRun   // rise per metre outward
        fun d(o: Double, z: Double) = z - (zEdge + k * dir * (o - edge))  // ground minus slope line
        val limit = edge + dir * t.maxDaylightWidthM
        // Walk ground vertices outward from the edge.
        var pO = edge; var pD = d(edge, zGround)
        val idx = (0 until g.size).let { if (dir > 0) it.filter { i -> g.offsetAt(i) > edge } else it.filter { i -> g.offsetAt(i) < edge }.reversed() }
        for (i in idx) {
            val qO = g.offsetAt(i); val qD = d(qO, g.elevationAtIndex(i))
            if ((qD <= 0) == (pD > 0) || qD == 0.0) {
                val o = if (qD == pD) qO else pO + (qO - pO) * (pD / (pD - qD))
                if (dir * (o - limit) > 0) return null
                return o to zEdge + k * dir * (o - edge)
            }
            pO = qO; pD = qD
            if (dir * (pO - limit) > 0) return null
        }
        return null
    }

    /** [cut area, fill area, cut first moment, fill first moment] between ground and design over the design's extent. */
    private fun areas(g: SectionLine, d: SectionLine): DoubleArray {
        val lo = d.offsetAt(0); val hi = d.offsetAt(d.size - 1)
        val xs = sortedSetOf(lo, hi)
        for (i in 0 until g.size) g.offsetAt(i).let { if (it > lo && it < hi) xs += it }
        for (i in 0 until d.size) xs += d.offsetAt(i)
        val out = DoubleArray(4)
        val x = xs.toDoubleArray()
        fun diff(o: Double) = g.elevationAt(o)!! - d.elevationAt(o)!!
        for (i in 1 until x.size) {
            val x0 = x[i - 1]; val x1 = x[i]; val d0 = diff(x0); val d1 = diff(x1)
            if ((d0 >= 0) == (d1 >= 0) || d0 == 0.0 || d1 == 0.0) piece(x0, x1, d0, d1, out)
            else { val xm = x0 + (x1 - x0) * d0 / (d0 - d1); piece(x0, xm, d0, 0.0, out); piece(xm, x1, 0.0, d1, out) }
        }
        return out
    }

    /** Linear d over [x0, x1] of one sign: area and first moment ∫x·d dx = (x1 − x0)/6·(x0(2d0 + d1) + x1(d0 + 2d1)). */
    private fun piece(x0: Double, x1: Double, d0: Double, d1: Double, out: DoubleArray) {
        val w = x1 - x0; if (w <= 0) return
        val area = w * (d0 + d1) / 2; val moment = w / 6 * (x0 * (2 * d0 + d1) + x1 * (d0 + 2 * d1))
        if (d0 + d1 > 0) { out[0] += area; out[2] += moment } else if (d0 + d1 < 0) { out[1] -= area; out[3] -= moment }
    }
}
