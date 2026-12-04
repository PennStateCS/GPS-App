package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Two-sided bounds on the directed Hausdorff distance h(A, B) = sup over a ∈ A of d(a, B).
 *
 * [lowerM] is the largest exact distance from a lattice sample of A to B: samples lie on A, so it cannot exceed h.
 * [upperM] = [lowerM] + [coveringRadiusM]: d(·, B) is 1-Lipschitz and every point of A is within the covering radius of
 * some sample, so h ≤ upper. Null bounds mean some sample had no surface within the search distance (h exceeds it).
 * Both hold up to floating-point rounding of the sample positions and distances (≈10⁻¹⁵ × coordinate magnitude).
 */
public class DirectedHausdorffBounds internal constructor(
    public val lowerM: Double?,
    public val upperM: Double?,
    /** Proven covering radius of the samples on A (largest sub-triangle edge / √3). */
    public val coveringRadiusM: Double,
    public val sampleCount: Int,
    public val unmatchedCount: Int,
) {
    override fun toString(): String = "DirectedHausdorffBounds([$lowerM, $upperM], ρ=$coveringRadiusM, n=$sampleCount, unmatched=$unmatchedCount)"
}

/** Symmetric bounds: max of the two directed bounds (H = max(h(A, B), h(B, A))). */
public class HausdorffBounds internal constructor(public val aToB: DirectedHausdorffBounds, public val bToA: DirectedHausdorffBounds) {
    public val lowerM: Double? get() = if (aToB.lowerM == null || bToA.lowerM == null) null else maxOf(aToB.lowerM, bToA.lowerM)
    public val upperM: Double? get() = if (aToB.upperM == null || bToA.upperM == null) null else maxOf(aToB.upperM, bToA.upperM)
    override fun toString(): String = "HausdorffBounds([$lowerM, $upperM])"
}

/**
 * Hausdorff bounds by deterministic lattice sampling with a proven covering radius, complementing the area-weighted
 * random sampling of [MeshComparison] (whose maximum remains a lower bound only).
 *
 * Each triangle with longest edge L is divided into n² similar sub-triangles, n = ⌈L / [spacingM]⌉, and sampled at the
 * sub-triangle vertices (barycentric (i/n, j/n), i + j ≤ n). Any point of a triangle lies within (longest edge)/√3 of
 * a vertex — the circumradius for an acute triangle, at most half the longest edge otherwise — so the covering radius
 * is at most [spacingM]/√3. Distances to the other surface are exact ([MeshSpatialIndex.nearestPoint]).
 *
 * Cost grows with area / spacing²; [maxSamples] bounds it (exceeded: IllegalArgumentException, choose a larger
 * spacing). Degenerate (zero-area) triangles are sampled along their extent like any other.
 */
public object HausdorffBoundsEstimator {
    public fun directed(a: TriangleMesh, b: MeshSpatialIndex, spacingM: Double, maxDistanceM: Double, maxSamples: Int = 5_000_000): DirectedHausdorffBounds {
        require(spacingM.isFinite() && spacingM > 0) { "Spacing must be positive" }
        require(!maxDistanceM.isNaN() && maxDistanceM >= 0 && maxSamples > 0)
        require(a.triangleCount > 0 && b.mesh.triangleCount > 0) { "Both meshes need triangles" }
        // Count first so the budget fails before any work.
        var total = 0L
        val ns = IntArray(a.triangleCount) { t ->
            val tri = a.triangle(t)
            val l = maxOf((tri.b - tri.a).norm(), (tri.c - tri.b).norm(), (tri.a - tri.c).norm())
            val n = maxOf(1, ceil(l / spacingM).toInt())
            total += (n + 1).toLong() * (n + 2) / 2
            require(total <= maxSamples) { "More than $maxSamples samples at spacing $spacingM m" }
            n
        }
        var lower = 0.0; var unmatched = 0; var rho = 0.0
        for (t in 0 until a.triangleCount) {
            val tri = a.triangle(t); val n = ns[t]
            val l = maxOf((tri.b - tri.a).norm(), (tri.c - tri.b).norm(), (tri.a - tri.c).norm())
            rho = maxOf(rho, l / n / sqrt(3.0))
            for (i in 0..n) for (j in 0..n - i) {
                val p: MeshPoint = tri.a + (tri.b - tri.a) * (i.toDouble() / n) + (tri.c - tri.a) * (j.toDouble() / n)
                val q = b.nearestPoint(p, maxDistanceM)
                if (q == null) unmatched++ else lower = maxOf(lower, q.distance)
            }
        }
        val ok = unmatched == 0
        return DirectedHausdorffBounds(if (ok) lower else null, if (ok) lower + rho else null, rho, total.toInt(), unmatched)
    }

    public fun symmetric(a: TriangleMesh, b: TriangleMesh, spacingM: Double, maxDistanceM: Double, maxSamples: Int = 5_000_000): HausdorffBounds {
        val ia = MeshSpatialIndex(a, 8); val ib = MeshSpatialIndex(b, 8)
        return HausdorffBounds(directed(a, ib, spacingM, maxDistanceM, maxSamples), directed(b, ia, spacingM, maxDistanceM, maxSamples))
    }
}
