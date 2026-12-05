package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import kotlin.math.abs

/**
 * The terrain height at a plan position, without choosing between surfaces. A mesh that is not single-valued (a bridge
 * over a road, an overhang, a roof over a floor, or overlapping duplicate data) has several heights at one position;
 * the caller decides which is meant.
 */
public sealed class TerrainElevation {
    /** The vertical line misses every face (outside the surface or in a hole). */
    public object Outside : TerrainElevation() { override fun toString(): String = "Outside" }

    /** Exactly one height (coincident hits on shared edges and vertices merged). */
    public class Single internal constructor(public val sample: SurfaceSample) : TerrainElevation() {
        override fun toString(): String = "Single(${sample.elevationM})"
    }

    /** Several distinct heights, highest first, each more than the merge tolerance apart. */
    public class Multiple internal constructor(samples: List<SurfaceSample>) : TerrainElevation() {
        public val samples: List<SurfaceSample> = java.util.Collections.unmodifiableList(ArrayList(samples))
        public val highest: SurfaceSample get() = samples.first()
        public val lowest: SurfaceSample get() = samples.last()
        /** Highest minus lowest height, metres. */
        public val spreadM: Double get() = highest.elevationM - lowest.elevationM
        override fun toString(): String = "Multiple(${samples.map { it.elevationM }})"
    }

    /**
     * More than [maxHits] faces cross the vertical line (counting shared-edge duplicates). Nothing is guessed from a
     * partial list: raise the budget or treat the position as unresolved.
     */
    public class HitLimitExceeded internal constructor(public val maxHits: Int) : TerrainElevation() {
        override fun toString(): String = "HitLimitExceeded($maxHits)"
    }
}

/**
 * Whether a mesh can be treated as a single-valued (2.5-D) terrain, from its edges alone (no plan-overlap search):
 * folded edges (two faces on the same side of their shared edge in plan, whatever the winding), edges shared by more
 * than two faces, and vertical faces (no plan area). Passing does not prove the absence of overlaps between faces that
 * share no edge; [TerrainSurface.elevationAt] reports those where they are sampled.
 */
public class TerrainValidation internal constructor(
    public val triangleCount: Int,
    public val verticalFaces: Int,
    public val foldedEdges: Int,
    public val nonManifoldEdges: Int,
    public val boundaryEdges: Int,
) {
    public val isSingleValuedByEdges: Boolean get() = foldedEdges == 0 && nonManifoldEdges == 0 && verticalFaces == 0
    override fun toString(): String = "TerrainValidation(triangles=$triangleCount, vertical=$verticalFaces, folded=$foldedEdges, nonManifold=$nonManifoldEdges, boundary=$boundaryEdges)"

    public companion object {
        /** Faces with plan area at most [planAreaTolerance] × (longest plan edge)² count as vertical. */
        public fun of(mesh: TriangleMesh, planAreaTolerance: Double = 1e-12): TerrainValidation {
            require(planAreaTolerance.isFinite() && planAreaTolerance >= 0)
            val v = mesh.vertices(); val f = mesh.indices()
            fun cross(a: Int, b: Int, c: Int) = (v[3 * b] - v[3 * a]) * (v[3 * c + 1] - v[3 * a + 1]) - (v[3 * b + 1] - v[3 * a + 1]) * (v[3 * c] - v[3 * a])
            fun sq(a: Int, b: Int) = (v[3 * a] - v[3 * b]).let { it * it } + (v[3 * a + 1] - v[3 * b + 1]).let { it * it }
            var vertical = 0
            // Edge (lo, hi) → first face's opposite vertex, then a marker once resolved.
            val first = HashMap<Long, Int>(f.size * 2); val count = HashMap<Long, Int>(f.size * 2)
            var folded = 0
            for (t in 0 until f.size / 3) {
                val a = f[3 * t]; val b = f[3 * t + 1]; val c = f[3 * t + 2]
                if (abs(cross(a, b, c)) <= planAreaTolerance * maxOf(sq(a, b), sq(b, c), sq(a, c))) vertical++
                for ((p, q, o) in listOf(Triple(a, b, c), Triple(b, c, a), Triple(c, a, b))) {
                    val lo = minOf(p, q); val hi = maxOf(p, q); val key = (lo.toLong() shl 32) or hi.toLong()
                    val n = count.merge(key, 1, Int::plus)!!
                    if (n == 1) first[key] = o
                    else if (n == 2) {
                        val o1 = first.getValue(key)
                        // Same side of the edge line (strictly) ⇒ the faces overlap in plan.
                        if (cross(lo, hi, o1) * cross(lo, hi, o) > 0) folded++
                    }
                }
            }
            var nonManifold = 0; var boundary = 0
            for (n in count.values) { if (n > 2) nonManifold++ else if (n == 1) boundary++ }
            return TerrainValidation(f.size / 3, vertical, folded, nonManifold, boundary)
        }
    }
}
