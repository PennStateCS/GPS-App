package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshRay
import io.github.pennstatecs.geokit.models.spatial.MeshQueries
import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint

/** Pure helpers for tap-to-select among placed models (OpenInARFragment). */
internal object ModelPick {
    /**
     * World distance at which [ray] (unit direction) enters the axis-aligned box [b] = (minX, minY, minZ, maxX, maxY,
     * maxZ); 0 when the origin is inside; null when the ray misses the box (slab method).
     */
    fun rayAabbEntry(ray: MeshRay, b: FloatArray): Double? {
        if (b.size != 6 || b.any { !it.isFinite() } || (0..2).any { b[it] > b[it+3] }) return null
        val box = MeshBox(MeshPoint(b[0].toDouble(),b[1].toDouble(),b[2].toDouble()),
            MeshPoint(b[3].toDouble(),b[4].toDouble(),b[5].toDouble()))
        return MeshQueries.boxEntry(ray,box,Double.POSITIVE_INFINITY)
    }

    /** Conservative visibility gate for surveyed correspondence capture. An exact miss is
     * authoritative; an unindexed foreground bounding box is an uncertain occluder.
     * Unlike ordinary tap selection, a screen-space fallback is never accepted.
     */
    enum class Occlusion { CLEAR, EXACT_FOREGROUND, POSSIBLE_FOREGROUND }

    fun occlusion(targetDistance: Double, otherExactDistance: Double?, otherBoxEntry: Double?): Occlusion {
        require(targetDistance.isFinite() && targetDistance >= 0.0)
        if (otherExactDistance != null) {
            return if (otherExactDistance.isFinite() && otherExactDistance <= targetDistance)
                Occlusion.EXACT_FOREGROUND else Occlusion.CLEAR
        }
        return if (otherBoxEntry != null && otherBoxEntry <= targetDistance)
            Occlusion.POSSIBLE_FOREGROUND else Occlusion.CLEAR
    }

    /**
     * The selected key. [exact]: nearest model hit precisely by the tap ray (world distance, mesh BVH). [nearestEntry]:
     * nearest model WITHOUT a pick index whose world AABB the ray enters (world distance). [fallback]: the previous
     * nearest-centre choice among screen-space candidates. An approximate model in front of the exact hit wins
     * (foreground occlusion); with no exact hit the previous rule applies unchanged.
     */
    fun choose(exact: Pair<String, Double>?, nearestEntry: Pair<String, Double>?, fallback: String?): String? =
        exact?.let { e -> nearestEntry?.takeIf { it.second < e.second }?.first ?: e.first } ?: fallback
}
