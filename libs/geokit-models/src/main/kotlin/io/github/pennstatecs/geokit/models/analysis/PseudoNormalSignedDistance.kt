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
    public val report: MeshTopologyReport = MeshTopologyAnalysis.analyze(index.mesh, weldToleranceM)
    private val rep = MeshTopologyAnalysis.representatives(index.mesh, weldToleranceM)
    private val faceN: Array<MeshPoint?>
    private val edgeN = HashMap<Long, MeshPoint>()
    private val vertexN = HashMap<Int, MeshPoint>()

    public val isSupported: Boolean get() = report.supportsInsideOutside

    init {
        val mesh = index.mesh
        val f = mesh.indices()
        faceN = Array(mesh.triangleCount) { mesh.triangle(it).normal() }
        if (isSupported) {
            for (t in 0 until mesh.triangleCount) {
                val n = faceN[t] ?: continue
                val ids = IntArray(3) { rep[f[3 * t + it]] }
                for (k in 0..2) {
                    val key = MeshTopologyAnalysis.edgeKey(ids[k], ids[(k + 1) % 3])
                    edgeN[key] = (edgeN[key] ?: MeshPoint(0.0, 0.0, 0.0)) + n
                    // Angle of this face at vertex k.
                    val p = mesh.vertex(ids[k]); val a = mesh.vertex(ids[(k + 1) % 3]) - p; val b = mesh.vertex(ids[(k + 2) % 3]) - p
                    val angle = acos((a.dot(b) / (a.norm() * b.norm())).coerceIn(-1.0, 1.0))
                    vertexN[ids[k]] = (vertexN[ids[k]] ?: MeshPoint(0.0, 0.0, 0.0)) + n * angle
                }
            }
        }
    }

    /** Signed distance from [point], or null when no surface lies within [maxDistance]. */
    public fun distance(point: MeshPoint, maxDistance: Double): SignedSurfaceDistance? {
        require(maxDistance.isFinite() && maxDistance >= 0.0) { "Search distance must be finite and non-negative" }
        val near = index.nearestPoint(point, maxDistance) ?: return null
        val mesh = index.mesh
        val t = near.triangleIndex
        val f = mesh.indices()
        val ids = IntArray(3) { rep[f[3 * t + it]] }
        val bary = mesh.triangle(t).barycentric(near.point)
        val w = if (bary == null) doubleArrayOf(1.0, 0.0, 0.0) else doubleArrayOf(bary.a, bary.b, bary.c)
        val small = w.map { it <= EPS }
        val feature = when (small.count { it }) { 0 -> ClosestFeature.FACE; 1 -> ClosestFeature.EDGE; else -> ClosestFeature.VERTEX }
        fun result(signed: Double?, reason: SignUnavailableReason?) =
            SignedSurfaceDistance(point, near.point, t, near.distance, feature, signed, reason)
        if (!isSupported) return result(null, SignUnavailableReason.UNSUPPORTED_TOPOLOGY)
        if (near.distance == 0.0) return result(null, SignUnavailableReason.ON_SURFACE)
        val normal: MeshPoint? = when (feature) {
            ClosestFeature.FACE -> faceN[t]
            ClosestFeature.EDGE -> { val k = small.indexOf(true); edgeN[MeshTopologyAnalysis.edgeKey(ids[(k + 1) % 3], ids[(k + 2) % 3])] }
            ClosestFeature.VERTEX -> vertexN[ids[w.indices.maxBy { w[it] }]]
        }
        val d = point - near.point
        val s = normal?.let { d.dot(it) } ?: 0.0
        val scale = d.norm() * (normal?.norm() ?: 0.0)
        if (normal == null || kotlin.math.abs(s) <= 1e-12 * scale) return result(null, SignUnavailableReason.TANGENTIAL)
        return result(if (s > 0) near.distance else -near.distance, null)
    }

    private companion object {
        /** Barycentric weight at or below which the closest point is on an edge or vertex. */
        const val EPS = 1e-9
    }
}
