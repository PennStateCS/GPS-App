package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import kotlin.math.abs

class MeshComparisonTest {
    private fun plane(z: Double, size: Double = 1.0, ox: Double = 0.0) =
        TriangleMesh(doubleArrayOf(ox, 0.0, z, ox + size, 0.0, z, ox + size, size, z, ox, size, z), intArrayOf(0, 1, 2, 0, 2, 3))
    private fun idx(m: TriangleMesh) = MeshSpatialIndex(m, 4)

    @Test fun samplingIsDeterministicAreaWeightedAndOnSurface() {
        // Two triangles: areas 1 and 3 (a 1 × 2 and a 3 × 2 right triangle).
        val m = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 2.0, 0.0, 10.0, 0.0, 0.0, 13.0, 0.0, 0.0, 10.0, 2.0, 0.0,
            20.0, 0.0, 0.0), intArrayOf(0, 1, 2, 6, 6, 6, 3, 4, 5, 6, 6, 6))
        val s1 = MeshSampling.areaWeighted(m, 4000, 7); val s2 = MeshSampling.areaWeighted(m, 4000, 7)
        assertEquals(s1.map { it.point }, s2.map { it.point })
        assertTrue(s1.none { it.triangleIndex == 1 || it.triangleIndex == 3 })   // zero-area never sampled
        assertEquals(1000.0, s1.count { it.triangleIndex == 0 }.toDouble(), 1.0)   // systematic: share to within one
        for (s in s1) { val tri = m.triangle(s.triangleIndex); val b = tri.barycentric(s.point)!!; assertTrue(minOf(b.a, b.b, b.c) >= -1e-12) }
        // Uniform within a triangle: mean of samples on triangle 2 approaches its centroid.
        val on2 = s1.filter { it.triangleIndex == 2 }
        assertEquals(11.0, on2.map { it.point.x }.average(), 0.05); assertEquals(2.0 / 3, on2.map { it.point.y }.average(), 0.03)
        assertTrue(MeshSampling.areaWeighted(m, 10, 8).map { it.point } != MeshSampling.areaWeighted(m, 10, 7).map { it.point })
        // Pinned values guard the generator against accidental change.
        val g = MeshSampling.SplitMix64(0)
        assertEquals(-2152535657050944081L, g.nextLong())
    }

    @Test fun offsetPlanesGiveExactDistancesAndStatistics() {
        val r = MeshComparison.compare(idx(plane(0.0)), idx(plane(0.25)), MeshComparisonOptions(2000, 1, maxDistanceM = 1.0, toleranceM = 0.3))
        assertEquals(0.25, r.approximateHausdorffM!!, 1e-12); assertEquals(0.5, r.chamferM!!, 1e-12); assertEquals(0.25, r.rmsM!!, 1e-12)
        assertEquals(1.0, r.referenceToTest.coverage, 0.0); assertEquals(1.0, r.testToReference.withinToleranceFraction, 0.0)
        assertEquals(0.25, r.referenceToTest.percentile(0.95)!!, 1e-12)
        val tight = MeshComparison.compare(idx(plane(0.0)), idx(plane(0.25)), MeshComparisonOptions(100, 1, maxDistanceM = 1.0, toleranceM = 0.2))
        assertEquals(0.0, tight.referenceToTest.withinToleranceFraction, 0.0)
    }

    @Test fun partialOverlapAndAsymmetry() {
        // Test plane covers x in [0.5, 1.5]: half of the reference is farther than the search radius.
        val r = MeshComparison.compare(idx(plane(0.0)), idx(plane(0.0, ox = 0.5)), MeshComparisonOptions(4000, 3, maxDistanceM = 0.1, toleranceM = 0.01))
        assertEquals(0.6, r.referenceToTest.coverage, 0.01)   // x ≥ 0.4 lies within 0.1 of the test plane
        assertTrue(r.hausdorffExceedsSearch); assertNull(r.approximateHausdorffM)
        // Small plane inside a large one: one direction is zero, the other is not.
        val big = plane(0.0, 3.0, -1.0); val small = plane(0.0)
        val a = MeshComparison.compare(idx(small), idx(big), MeshComparisonOptions(3000, 4, maxDistanceM = 10.0, toleranceM = 0.01))
        assertEquals(0.0, a.referenceToTest.maxM!!, 1e-14)   // coplanar: rounding in the closest-point computation only
        val d = a.testToReference.maxM!!
        // Big spans x ∈ [−1, 2], y ∈ [0, 3]: the true directed Hausdorff to the unit square is √(1² + 2²) at (−1, 3) and (2, 3).
        // The sample maximum is a lower bound that approaches it.
        assertTrue("d = $d", d <= kotlin.math.sqrt(5.0) + 1e-12 && d > 2.15)
        assertEquals(d, a.approximateHausdorffM!!, 0.0)
    }

    @Test fun convergenceWithSampleCount() {
        // Tilted plane against flat: mean distance over the unit square of z = 0.2x is 0.1 (when x ∈ [0, 1]).
        val tilted = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.2, 1.0, 1.0, 0.2, 0.0, 1.0, 0.0), intArrayOf(0, 1, 2, 0, 2, 3))
        val errors = listOf(100, 10_000).map { n ->
            val r = MeshComparison.compare(idx(plane(0.0)), idx(tilted), MeshComparisonOptions(n, 9, maxDistanceM = 1.0, toleranceM = 0.0))
            abs(r.referenceToTest.meanM!! - 0.1 * kotlin.math.cos(kotlin.math.atan(0.2)))   // perpendicular distance to the tilted plane
        }
        assertTrue("errors $errors", errors[1] < 2e-4 && errors[1] < errors[0])
    }

    @Test fun cancellationAndInvalidInputs() {
        var polls = 0
        assertThrows(CancellationException::class.java) {
            MeshComparison.compare(idx(plane(0.0)), idx(plane(0.1)), MeshComparisonOptions(5000, maxDistanceM = 1.0, toleranceM = 0.1)) { ++polls > 3 }
        }
        assertEquals(4, polls)
        assertThrows(IllegalArgumentException::class.java) { MeshComparisonOptions(0, maxDistanceM = 1.0, toleranceM = 0.1) }
        assertThrows(IllegalArgumentException::class.java) { MeshComparisonOptions(10, maxDistanceM = Double.NaN, toleranceM = 0.1) }
        assertThrows(IllegalArgumentException::class.java) { MeshComparisonOptions(10, maxDistanceM = 1.0, toleranceM = -1.0) }
        val flat = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 2.0, 0.0, 0.0), intArrayOf(0, 1, 2))
        assertThrows(IllegalArgumentException::class.java) { MeshComparison.compare(idx(flat), idx(plane(0.0)), MeshComparisonOptions(10, maxDistanceM = 1.0, toleranceM = 0.1)) }
        assertTrue(MeshSampling.areaWeighted(flat, 10, 0).isEmpty())
        assertFalse(MeshComparisonOptions(10, maxDistanceM = 1.0, toleranceM = 0.0).toleranceM > 0)
    }
}
