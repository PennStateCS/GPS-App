package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import kotlin.math.acos

/** Which feature of the mesh the closest point lies on. */
public enum class ClosestFeature { FACE, EDGE, VERTEX }

/** Why no sign is reported. */
public enum class SignUnavailableReason {
    /** The mesh is open, non-manifold, inconsistently wound, or has degenerate or duplicate faces. */
    UNSUPPORTED_TOPOLOGY,
    /** The point lies on the surface (distance 0). */
    ON_SURFACE,
    /** The offset is perpendicular to the pseudo-normal to rounding (no side can be decided). */
    TANGENTIAL,
}

/**
 * Distance to a mesh with a sign where one is well defined.
 *
 * - [distance]: exact unsigned distance.
 * - [signedDistance]: +[distance] outside (the side the outward normals point to), −[distance] inside, or null with
 *   [unavailable] giving the reason. Never guessed.
 */
public class SignedSurfaceDistance internal constructor(
    public val point: MeshPoint,
    public val closest: MeshPoint,
    public val triangleIndex: Int,
    public val distance: Double,
    public val feature: ClosestFeature,
    public val signedDistance: Double?,
    public val unavailable: SignUnavailableReason?,
)

/**
 * Inside/outside signed distance by angle-weighted pseudo-normals (Bærentzen and Aanæs, "Signed distance computation
 * using the angle weighted pseudonormal", IEEE TVCG 11(3), 2005). The sign of (p − c)·N, with c the closest surface point
 * and N the pseudo-normal of the face, edge or vertex containing c, is exact for closed, manifold, consistently wound
 * meshes, including at edges and vertices of concave regions where the face normal alone fails.
 *
 * Construction analyses the topology once ([report]). If it does not support inside/outside
 * ([MeshTopologyReport.supportsInsideOutside]), every query still returns the unsigned distance with reason
 * [SignUnavailableReason.UNSUPPORTED_TOPOLOGY]. For open surfaces, [SurfaceComparison] gives a local face-normal offset
 * where the closest point is interior to a face.
 *
 * Immutable and thread-safe after construction. [weldToleranceM] has the same meaning as in [MeshTopologyAnalysis.analyze].
 */
public class PseudoNormalSignedDistance(public val index: MeshSpatialIndex, public val weldToleranceM: Double? = null) {
    private val analysis = MeshTopologyAnalysis.analysis(index.mesh, weldToleranceM)
    public val report: MeshTopologyReport = analysis.report
    private val faces = analysis.faces
    private val rep = analysis.rep
    /** Unit face normals, xyz per face; NaN for degenerate faces. */
    private val faceN: DoubleArray
    /** Angle-weighted vertex pseudo-normals, xyz per (representative) vertex. */
    private val vertexN: DoubleArray

    public val isSupported: Boolean get() = report.supportsInsideOutside

    init {
        val mesh = index.mesh
        val t = mesh.triangleCount
        faceN = DoubleArray(3 * t) { Double.NaN }
        for (i in 0 until t) mesh.triangle(i).normal()?.let { faceN[3 * i] = it.x; faceN[3 * i + 1] = it.y; faceN[3 * i + 2] = it.z }
        vertexN = DoubleArray(if (isSupported) 3 * mesh.vertexCount else 0)
        if (isSupported) {
            for (i in 0 until t) for (k in 0..2) {
                val id = rep[faces[3 * i + k]]
                val p = mesh.vertex(id); val a = mesh.vertex(rep[faces[3 * i + (k + 1) % 3]]) - p; val b = mesh.vertex(rep[faces[3 * i + (k + 2) % 3]]) - p
                val angle = acos((a.dot(b) / (a.norm() * b.norm())).coerceIn(-1.0, 1.0))
                for (c in 0..2) vertexN[3 * id + c] += faceN[3 * i + c] * angle
            }
        }
    }

    /** Signed distance from [point], or null when no surface lies within [maxDistance]. */
    public fun distance(point: MeshPoint, maxDistance: Double): SignedSurfaceDistance? {
        require(maxDistance.isFinite() && maxDistance >= 0.0) { "Search distance must be finite and non-negative" }
        val near = index.nearestPoint(point, maxDistance) ?: return null
        val t = near.triangleIndex
        val bary = index.mesh.triangle(t).barycentric(near.point)
        val w = if (bary == null) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(bary.a, bary.b, bary.c)
        var smallCount = 0; var firstSmall = -1
        for (k in 0..2) if (w[k] <= EPS) { smallCount++; if (firstSmall < 0) firstSmall = k }
        val feature = when (smallCount) { 0 -> ClosestFeature.FACE; 1 -> ClosestFeature.EDGE; else -> ClosestFeature.VERTEX }
        fun result(signed: Double?, reason: SignUnavailableReason?) =
            SignedSurfaceDistance(point, near.point, t, near.distance, feature, signed, reason)
        if (!isSupported) return result(null, SignUnavailableReason.UNSUPPORTED_TOPOLOGY)
        if (near.distance == 0.0) return result(null, SignUnavailableReason.ON_SURFACE)
        val n = DoubleArray(3)
        when (feature) {
            ClosestFeature.FACE -> for (c in 0..2) n[c] = faceN[3 * t + c]
            ClosestFeature.EDGE -> {
                // Barycentric weight k is zero on the edge opposite vertex k, which is edge (k + 1 → k + 2), slot (k + 1) % 3.
                val slot = (firstSmall + 1) % 3
                val other = analysis.neighbour[3 * t + slot]
                for (c in 0..2) n[c] = faceN[3 * t + c] + (if (other >= 0) faceN[3 * other + c] else 0.0)
            }
            ClosestFeature.VERTEX -> {
                var best = 0; for (k in 1..2) if (w[k] > w[best]) best = k
                val id = rep[faces[3 * t + best]]
                for (c in 0..2) n[c] = vertexN[3 * id + c]
            }
        }
        val dx = point.x - near.point.x; val dy = point.y - near.point.y; val dz = point.z - near.point.z
        val s = dx * n[0] + dy * n[1] + dz * n[2]
        val scale = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) * kotlin.math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
        if (!(scale > 0.0) || kotlin.math.abs(s) <= 1e-12 * scale) return result(null, SignUnavailableReason.TANGENTIAL)
        return result(if (s > 0) near.distance else -near.distance, null)
    }

    private companion object {
        /** Barycentric weight at or below which the closest point is on an edge or vertex. */
        const val EPS = 1e-9
    }
}
