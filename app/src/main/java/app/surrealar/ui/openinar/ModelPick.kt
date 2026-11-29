package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshRay

/** Pure helpers for tap-to-select among placed models (OpenInARFragment). */
internal object ModelPick {
    /**
     * World distance at which [ray] (unit direction) enters the axis-aligned box [b] = (minX, minY, minZ, maxX, maxY,
     * maxZ); 0 when the origin is inside; null when the ray misses the box (slab method).
     */
    fun rayAabbEntry(ray: MeshRay, b: FloatArray): Double? {
        val o = doubleArrayOf(ray.origin.x, ray.origin.y, ray.origin.z); val d = doubleArrayOf(ray.direction.x, ray.direction.y, ray.direction.z)
        var near = 0.0; var far = Double.POSITIVE_INFINITY
        for (k in 0..2) {
            val lo = b[k].toDouble(); val hi = b[k + 3].toDouble()
            if (d[k] == 0.0) { if (o[k] < lo || o[k] > hi) return null; continue }
            var t1 = (lo - o[k]) / d[k]; var t2 = (hi - o[k]) / d[k]
            if (t1 > t2) { val t = t1; t1 = t2; t2 = t }
            near = maxOf(near, t1); far = minOf(far, t2)
            if (near > far) return null
        }
        return near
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
