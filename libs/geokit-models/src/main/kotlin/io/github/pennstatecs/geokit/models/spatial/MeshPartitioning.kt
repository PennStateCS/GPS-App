package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh

/** One partition: the source triangle indices it owns (ascending) and the tight bounds of those triangles. */
public class MeshPartition internal constructor(public val id: Int, triangles: IntArray, public val bounds: MeshBox) {
    private val t = triangles
    public val triangleCount: Int get() = t.size
    public fun triangles(): IntArray = t.copyOf()
}

/**
 * A balanced partition of a mesh's triangles: every triangle (zero-area ones included) is owned by exactly one
 * partition. Partitions' bounds may overlap (triangles straddle split planes and stay whole); [overlapVolumeFraction]
 * reports how much.
 */
public class MeshPartitioning internal constructor(partitions: List<MeshPartition>, private val owner: IntArray) {
    public val partitions: List<MeshPartition> = java.util.Collections.unmodifiableList(ArrayList(partitions))
    /** The partition owning triangle [triangleIndex]. */
    public fun partitionOf(triangleIndex: Int): Int = owner[triangleIndex]

    /** Σ pairwise bounds-intersection volume / Σ bounds volume (0 when partitions are disjoint boxes; may exceed 1). */
    public val overlapVolumeFraction: Double get() {
        fun vol(b: MeshBox) = b.size().let { it.x * it.y * it.z }
        val total = partitions.sumOf { vol(it.bounds) }
        if (total <= 0.0) return 0.0
        var overlap = 0.0
        for (i in partitions.indices) for (j in i + 1 until partitions.size) {
            val a = partitions[i].bounds; val b = partitions[j].bounds
            val dx = minOf(a.max.x, b.max.x) - maxOf(a.min.x, b.min.x)
            val dy = minOf(a.max.y, b.max.y) - maxOf(a.min.y, b.min.y)
            val dz = minOf(a.max.z, b.max.z) - maxOf(a.min.z, b.min.z)
            if (dx > 0 && dy > 0 && dz > 0) overlap += dx * dy * dz
        }
        return overlap / total
    }

    public companion object {
        /**
         * Recursive median split of triangle centroids along the longest axis of their bounds until each part has at
         * most [maxTrianglesPerPartition] triangles. Sizes of sibling parts differ by at most one; the result has
         * ⌈n / max⌉ to about 2n / max partitions. Ties in centroid coordinate are broken by triangle index, so the result
         * is deterministic. Iterative (no recursion depth limit). O(n log² n).
         */
        public fun medianSplit(mesh: TriangleMesh, maxTrianglesPerPartition: Int): MeshPartitioning {
            require(maxTrianglesPerPartition >= 1) { "Partition size must be positive" }
            val n = mesh.triangleCount
            require(n >= 1) { "Mesh has no triangles" }
            val c = Array(n) { mesh.triangle(it).centroid() }
            val idx = IntArray(n) { it }
            val leaves = ArrayList<IntArray>()
            val stack = ArrayDeque<IntArray>().apply { add(intArrayOf(0, n)) }
            while (stack.isNotEmpty()) {
                val (lo, hi) = stack.removeLast().let { it[0] to it[1] }
                if (hi - lo <= maxTrianglesPerPartition) { leaves += idx.copyOfRange(lo, hi); continue }
                var mnx = Double.POSITIVE_INFINITY; var mny = mnx; var mnz = mnx; var mxx = Double.NEGATIVE_INFINITY; var mxy = mxx; var mxz = mxx
                for (k in lo until hi) { val p = c[idx[k]]; mnx = minOf(mnx, p.x); mny = minOf(mny, p.y); mnz = minOf(mnz, p.z); mxx = maxOf(mxx, p.x); mxy = maxOf(mxy, p.y); mxz = maxOf(mxz, p.z) }
                val ex = mxx - mnx; val ey = mxy - mny; val ez = mxz - mnz
                val axis = if (ex >= ey && ex >= ez) 0 else if (ey >= ez) 1 else 2
                fun key(t: Int) = when (axis) { 0 -> c[t].x; 1 -> c[t].y; else -> c[t].z }
                val part = idx.copyOfRange(lo, hi).sortedWith(compareBy<Int>({ key(it) }, { it }))
                for (k in part.indices) idx[lo + k] = part[k]
                val mid = lo + (hi - lo) / 2
                stack.add(intArrayOf(mid, hi)); stack.add(intArrayOf(lo, mid))
            }
            // Leaves were produced depth-first, left part first: ids follow the spatial ordering of the splits.
            val owner = IntArray(n)
            val parts = leaves.mapIndexed { id, ts ->
                ts.sort()
                var mn = MeshPoint(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE); var mx = MeshPoint(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
                for (t in ts) {
                    owner[t] = id
                    val tri = mesh.triangle(t)
                    for (p in listOf(tri.a, tri.b, tri.c)) { mn = MeshPoint(minOf(mn.x, p.x), minOf(mn.y, p.y), minOf(mn.z, p.z)); mx = MeshPoint(maxOf(mx.x, p.x), maxOf(mx.y, p.y), maxOf(mx.z, p.z)) }
                }
                MeshPartition(id, ts, MeshBox(mn, mx))
            }
            return MeshPartitioning(parts, owner)
        }
    }
}
