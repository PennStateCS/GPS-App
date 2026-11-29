package app.surrealar.ui.openinar

/** Conservative retained JVM geometry accounting; excludes Filament/native textures and transient parser allocations. */
internal object GeometryIndexBudget {
    const val MIB = 1024L * 1024L
    fun capacity(heapMax: Long): Long = (heapMax / 8).coerceIn(0L, 64 * MIB)
    // Packed XYZ, faces, permutation and generous BVH/object overhead, plus fixed overhead.
    fun estimate(vertices: Int, triangles: Int): Long {
        require(vertices >= 0 && triangles >= 0)
        return MIB + 32L * vertices + 96L * triangles
    }

    /** Scale both extraction ceilings down together on smaller JVM heaps. */
    fun limits(capacity: Long): Pair<Int, Int> {
        val maxV = ModelGeometryAvailability.MAX_VERTICES
        val maxT = ModelGeometryAvailability.MAX_TRIANGLES
        val fraction = ((capacity - MIB).coerceAtLeast(0L).toDouble() /
            (32L * maxV + 96L * maxT)).coerceIn(0.0, 1.0)
        return (maxV * fraction).toInt().coerceAtLeast(1) to
            (maxT * fraction).toInt().coerceAtLeast(1)
    }

    data class Entry(val key: String, val bytes: Long, val lastUsed: Long, val protected: Boolean)

    /** Return a deterministic eviction plan, or null if the request cannot fit even after eviction. */
    fun evictionPlan(capacity: Long, requested: Long, entries: List<Entry>): List<String>? {
        require(capacity >= 0 && requested >= 0 && entries.all { it.bytes >= 0 })
        if (requested > capacity) return null
        var remaining = capacity - requested - entries.sumOf { it.bytes }
        val evictions = mutableListOf<String>()
        for (entry in entries.filterNot { it.protected }.sortedWith(compareBy<Entry> { it.lastUsed }.thenBy { it.key })) {
            if (remaining >= 0) break
            remaining += entry.bytes
            evictions += entry.key
        }
        return if (remaining >= 0) evictions else null
    }
}
