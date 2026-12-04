package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import io.github.pennstatecs.geokit.stats.RobustStatistics
import java.util.concurrent.CancellationException
import kotlin.math.sqrt

/** A surface sample: a point on triangle [triangleIndex] of the sampled mesh. */
public class SurfaceSample internal constructor(public val point: MeshPoint, public val triangleIndex: Int)

/**
 * Deterministic area-weighted surface sampling.
 *
 * Triangles are chosen by systematic sampling on the cumulative area (one random offset, then evenly spaced), so each
 * triangle receives its area share of the samples to within one, and the position inside the triangle is uniform. The
 * random source is a fixed SplitMix64 generator implemented here, so a given (mesh, count, seed) yields the same samples
 * on every platform and library version. Zero-area triangles are never sampled.
 */
public object MeshSampling {
    /** [count] samples of [mesh]; empty when the mesh has no area. */
    public fun areaWeighted(mesh: TriangleMesh, count: Int, seed: Long): List<SurfaceSample> {
        require(count >= 0) { "Sample count must be non-negative" }
        val n = mesh.triangleCount
        val cumulative = DoubleArray(n)
        var sum = 0.0; var comp = 0.0
        for (t in 0 until n) {
            val y = mesh.triangle(t).area() - comp; val next = sum + y; comp = (next - sum) - y; sum = next
            cumulative[t] = sum
        }
        require(sum.isFinite()) { "Mesh area is not finite" }
        if (count == 0 || sum <= 0.0) return emptyList()
        val rng = SplitMix64(seed)
        val offset = rng.nextDouble()
        val out = ArrayList<SurfaceSample>(count)
        // The last triangle with area: trailing zero-area triangles must not catch a rounding-level overshoot.
        var last = n - 1
        while (last > 0 && cumulative[last] == cumulative[last - 1]) last--
        var t = 0
        for (k in 0 until count) {
            val target = (k + offset) / count * sum
            // Stops at the first t with cumulative[t] > target ≥ cumulative[t − 1], which has positive area.
            while (t < last && cumulative[t] <= target) t++
            val tri = mesh.triangle(t)
            val r1 = sqrt(rng.nextDouble()); val r2 = rng.nextDouble()
            // Uniform point: a(1 − √u) + b√u(1 − v) + c√u·v (Osada et al. 2002), formed relative to a.
            out.add(SurfaceSample(tri.a + (tri.b - tri.a) * (r1 * (1 - r2)) + (tri.c - tri.a) * (r1 * r2), t))
        }
        return java.util.Collections.unmodifiableList(out)
    }

    /** SplitMix64 (Steele, Lea and Flood 2014): stable, fast, adequate for sampling (not cryptographic). */
    internal class SplitMix64(private var state: Long) {
        fun nextLong(): Long {
            state += -0x61c8864680b583ebL
            var z = state
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
        /** Uniform in [0, 1) with 53 random bits. */
        fun nextDouble(): Double = (nextLong() ushr 11) * (1.0 / (1L shl 53))
    }
}

/** Options for [MeshComparison.compare]. */
public class MeshComparisonOptions(
    /** Samples drawn on each mesh (each direction). */
    public val samplesPerDirection: Int = 10_000,
    public val seed: Long = 0L,
    /** Search radius; a sample with no surface within it is UNMATCHED (counted, never given a distance). */
    public val maxDistanceM: Double,
    /** Distance at or below which a matched sample counts as within tolerance. */
    public val toleranceM: Double,
) {
    init {
        require(samplesPerDirection > 0) { "Sample count must be positive" }
        require(maxDistanceM.isFinite() && maxDistanceM > 0.0) { "Search distance must be finite and positive" }
        require(toleranceM.isFinite() && toleranceM >= 0.0) { "Tolerance must be finite and non-negative" }
    }
}

/**
 * Distances from samples of one mesh to the other surface (one direction).
 *
 * Each sample's distance is the exact distance to the other surface; the statistics are over samples, so they ESTIMATE
 * the area-weighted surface statistics. [maxM] is a LOWER BOUND on the directed Hausdorff distance (the true supremum
 * may occur between samples). Statistics are over matched samples only; null when none matched.
 */
public class DirectedSurfaceDistances internal constructor(
    public val sampleCount: Int,
    public val unmatchedCount: Int,
    public val toleranceM: Double,
    distances: DoubleArray,
) {
    private val sorted = distances.sortedArray()
    public val matchedCount: Int get() = sorted.size
    /** Fraction of samples with a surface within the search distance (an estimate of covered area fraction). */
    public val coverage: Double get() = matchedCount.toDouble() / sampleCount
    /** Fraction of ALL samples within tolerance (unmatched samples count as outside). */
    public val withinToleranceFraction: Double get() = sorted.count { it <= toleranceM }.toDouble() / sampleCount
    public val meanM: Double? get() = if (sorted.isEmpty()) null else sorted.sum() / sorted.size
    public val rmsM: Double? get() = if (sorted.isEmpty()) null else RobustStatistics.rms(sorted)
    public val maxM: Double? get() = sorted.lastOrNull()
    /** Linear-interpolated percentile (0 ≤ [p] ≤ 1) of matched distances. */
    public fun percentile(p: Double): Double? = if (sorted.isEmpty()) null else RobustStatistics.quantile(sorted, p)
    public fun distances(): DoubleArray = sorted.copyOf()
}

/**
 * Bidirectional sampled comparison of two surfaces.
 *
 * - [approximateHausdorffM]: max of both directed maxima. It is a sample-based LOWER BOUND on the symmetric Hausdorff
 *   distance and is never exact. Null when either direction has unmatched samples (the true value then exceeds the
 *   search distance; see [hausdorffExceedsSearch]) or no matches.
 * - [chamferM]: mean(A→B) + mean(B→A) of unsquared distances (some literature uses squared distances or the average of
 *   the two; compare like with like). Over matched samples only.
 * - [rmsM]: RMS of all matched distances from both directions pooled.
 */
public class MeshComparisonResult internal constructor(
    public val options: MeshComparisonOptions,
    public val referenceToTest: DirectedSurfaceDistances,
    public val testToReference: DirectedSurfaceDistances,
) {
    public val hausdorffExceedsSearch: Boolean get() = referenceToTest.unmatchedCount > 0 || testToReference.unmatchedCount > 0
    public val approximateHausdorffM: Double? get() {
        if (hausdorffExceedsSearch) return null
        val a = referenceToTest.maxM ?: return null; val b = testToReference.maxM ?: return null
        return maxOf(a, b)
    }
    public val chamferM: Double? get() {
        val a = referenceToTest.meanM ?: return null; val b = testToReference.meanM ?: return null
        return a + b
    }
    public val rmsM: Double? get() {
        val all = referenceToTest.distances() + testToReference.distances()
        return if (all.isEmpty()) null else RobustStatistics.rms(all)
    }
}

/** Mesh-to-mesh comparison by deterministic area-weighted sampling. Both meshes must share one metric frame. */
public object MeshComparison {
    private const val CANCEL_CHECK_INTERVAL = 256

    /**
     * Compare [reference] and [test]. [isCancelled] is polled every few hundred samples; when it returns true a
     * [CancellationException] is thrown and no partial result is returned. Throws if either mesh has no area.
     */
    public fun compare(
        reference: MeshSpatialIndex,
        test: MeshSpatialIndex,
        options: MeshComparisonOptions,
        isCancelled: () -> Boolean = { false },
    ): MeshComparisonResult {
        val a = MeshSampling.areaWeighted(reference.mesh, options.samplesPerDirection, options.seed)
        val b = MeshSampling.areaWeighted(test.mesh, options.samplesPerDirection, options.seed xor SEED_MIX)
        require(a.isNotEmpty() && b.isNotEmpty()) { "Both meshes must have non-zero area" }
        return MeshComparisonResult(options, directed(a, test, options, isCancelled), directed(b, reference, options, isCancelled))
    }

    private fun directed(samples: List<SurfaceSample>, target: MeshSpatialIndex, o: MeshComparisonOptions, isCancelled: () -> Boolean): DirectedSurfaceDistances {
        val d = DoubleArray(samples.size); var m = 0; var unmatched = 0
        for ((k, s) in samples.withIndex()) {
            if (k % CANCEL_CHECK_INTERVAL == 0 && isCancelled()) throw CancellationException("Mesh comparison cancelled")
            val near = target.nearestPoint(s.point, o.maxDistanceM)
            if (near == null) unmatched++ else d[m++] = near.distance
        }
        return DirectedSurfaceDistances(samples.size, unmatched, o.toleranceM, d.copyOf(m))
    }

    /** Decorrelates the second mesh's sample stream from the first's. */
    private const val SEED_MIX = 0x5DEECE66DL
}
