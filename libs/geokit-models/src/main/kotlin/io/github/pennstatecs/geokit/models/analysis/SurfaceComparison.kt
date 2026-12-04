package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import io.github.pennstatecs.geokit.stats.RobustStatistics
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Distance from one point to a reference surface.
 *
 * - [distance] is the exact unsigned Euclidean distance to the closest surface point (metres when the mesh is in metres).
 * - [signedDistance] is positive on the side the closest triangle's normal points to (counter-clockwise winding,
 *   right-hand rule), or null when the sign is not well defined: the closest point lies on an edge or vertex
 *   (within [SurfaceComparison.EDGE_TOLERANCE] in barycentric terms), the triangle is degenerate, or the point is on the
 *   surface. On an edge the two adjacent faces can disagree, so no sign is guessed.
 *
 * The sign is only meaningful if the mesh has consistent winding and, for "inside/outside", is closed. This class does
 * not check either; meshes from IFC or glTF exporters often have mixed winding.
 */
public class SurfaceDistance internal constructor(
    public val point: MeshPoint,
    public val closest: MeshPoint,
    public val triangleIndex: Int,
    public val distance: Double,
    public val signedDistance: Double?,
)

/**
 * Summary of point-to-surface distances. Percentiles are of unsigned distance. [withinTolerance] counts points whose
 * unsigned distance is at most the caller's tolerance. [unmatched] counts points with no surface within the search
 * radius; they are excluded from every statistic, so a comparison with many unmatched points is not representative.
 *
 * These describe how a point set departs from a model. They do not establish which one is correct.
 */
public class SurfaceComparisonSummary internal constructor(
    distances: List<SurfaceDistance>,
    public val unmatched: Int,
    public val tolerance: Double,
) {
    public val distances: List<SurfaceDistance> = java.util.Collections.unmodifiableList(ArrayList(distances))
    public val matched: Int get() = distances.size
    public val withinTolerance: Int = distances.count { it.distance <= tolerance }
    public val rms: Double? = if (distances.isEmpty()) null else sqrt(distances.sumOf { it.distance * it.distance } / distances.size)
    public val max: Double? = distances.maxOfOrNull { it.distance }
    public val median: Double? = percentile(0.5)
    public val p95: Double? = percentile(0.95)
    /** Mean of the defined signed distances (a systematic offset indicator), and how many had a defined sign. */
    public val meanSigned: Double? = distances.mapNotNull { it.signedDistance }.takeIf { it.isNotEmpty() }?.average()
    public val signedCount: Int = distances.count { it.signedDistance != null }

    public fun percentile(p: Double): Double? =
        if (distances.isEmpty()) null else RobustStatistics.quantile(DoubleArray(distances.size) { distances[it].distance }, p)
}

public object SurfaceComparison {
    /** Barycentric margin within which the closest point is treated as lying on an edge or vertex. */
    public const val EDGE_TOLERANCE: Double = 1e-9

    /**
     * Distance from [point] to the surface of [index]'s own mesh; null beyond [maxDistance] or for an empty mesh.
     * The mesh is taken from the index, so triangle indices always refer to the mesh the index was built from.
     */
    public fun distance(index: MeshSpatialIndex, point: MeshPoint, maxDistance: Double): SurfaceDistance? {
        require(maxDistance.isFinite() && maxDistance >= 0.0) { "Search distance must be finite and non-negative" }
        val near = index.nearestPoint(point, maxDistance) ?: return null
        val tri = index.mesh.triangle(near.triangleIndex)
        val normal = tri.normal()
        val bary = tri.barycentric(near.point)
        val interior = bary != null && minOf(bary.a, bary.b, bary.c) > EDGE_TOLERANCE
        val signed = if (normal != null && interior && near.distance > 0.0) {
            val s = (point - near.point).dot(normal)
            // The offset should be along the normal; if it is not (rounding at the face), do not report a sign.
            if (abs(abs(s) - near.distance) <= 1e-9 * (near.distance + 1.0)) (if (s >= 0) near.distance else -near.distance) else null
        } else null
        return SurfaceDistance(point, near.point, near.triangleIndex, near.distance, signed)
    }

    /** Compares every point with the reference surface. [tolerance] only sets [SurfaceComparisonSummary.withinTolerance]. */
    public fun compare(index: MeshSpatialIndex, points: List<MeshPoint>, maxDistance: Double,
                       tolerance: Double): SurfaceComparisonSummary {
        require(tolerance.isFinite() && tolerance >= 0.0) { "Tolerance must be finite and non-negative" }
        require(maxDistance.isFinite() && maxDistance >= 0.0) { "Search distance must be finite and non-negative" }
        val found = ArrayList<SurfaceDistance>(points.size)
        var unmatched = 0
        for (p in points) distance(index, p, maxDistance)?.let { found.add(it) } ?: unmatched++
        return SurfaceComparisonSummary(found, unmatched, tolerance)
    }
}
