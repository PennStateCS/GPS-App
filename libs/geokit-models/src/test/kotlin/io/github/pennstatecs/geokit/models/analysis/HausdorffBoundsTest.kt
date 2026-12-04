package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import io.github.pennstatecs.geokit.models.terrain.gridTin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt
import kotlin.random.Random

class HausdorffBoundsTest {
    @Test fun offsetPlanesAreBracketed() {
        val a = gridTin(6, 0.0, 0.0, 30.0, 30.0, 1) { _, _ -> 0.0 }
        val b = gridTin(4, 0.0, 0.0, 30.0, 30.0, 2, jitter = 0.0) { _, _ -> 0.25 }
        val h = HausdorffBoundsEstimator.symmetric(a, b, 0.5, 10.0)
        // Same plan extent, 0.25 m apart: H = 0.25 exactly (every sample on either is 0.25 from the other).
        assertEquals(0.25, h.lowerM!!, 1e-12)
        assertTrue(h.upperM!! >= 0.25); assertTrue(h.upperM!! - h.lowerM!! <= 0.5 / sqrt(3.0) + 1e-12)
    }

    @Test fun aNarrowSpikeIsAlwaysWithinTheUpperBound() {
        // B: a flat square with one raised vertex (a spike of height 2 at (10, 10)); A: the flat square.
        val n = 20
        val flat = gridTin(n, 0.0, 0.0, 20.0, 20.0, 3, jitter = 0.0) { _, _ -> 0.0 }
        val v = flat.vertices(); val spike = (10 * (n + 1) + 10) * 3; v[spike + 2] = 2.0
        val b = TriangleMesh(v, flat.indices())
        val truth = 2.0 // the spike apex is 2 m from the plane; every other point of B is closer
        val ia = MeshSpatialIndex(flat, 8)
        for (spacing in listOf(5.0, 1.3, 0.37)) {
            val d = HausdorffBoundsEstimator.directed(b, ia, spacing, 10.0)
            assertTrue("$d", d.lowerM!! <= truth + 1e-12 && truth <= d.upperM!! + 1e-12)
        }
        // Random area sampling can miss it entirely; its maximum is only a lower bound.
        val sampled = MeshComparison.compare(MeshSpatialIndex(b, 8), ia, MeshComparisonOptions(samplesPerDirection = 200, seed = 1, maxDistanceM = 10.0, toleranceM = 0.01))
        assertTrue(sampled.referenceToTest.maxM!! <= truth)
    }

    @Test fun coveringRadiusIsAProvenBoundOnDenseProbes() {
        // Obtuse and acute triangles: every probe point is within ρ of the lattice samples.
        val r = Random(4)
        for (tri in listOf(doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 5.0, 8.66, 0.0), doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 9.0, 0.7, 0.3))) {
            val m = TriangleMesh(tri, intArrayOf(0, 1, 2))
            val spacing = 1.7
            val l = maxOf((m.triangle(0).b - m.triangle(0).a).norm(), (m.triangle(0).c - m.triangle(0).b).norm(), (m.triangle(0).a - m.triangle(0).c).norm())
            val nSub = kotlin.math.ceil(l / spacing).toInt()
            val t = m.triangle(0)
            val samples = (0..nSub).flatMap { i -> (0..nSub - i).map { j -> t.a + (t.b - t.a) * (i.toDouble() / nSub) + (t.c - t.a) * (j.toDouble() / nSub) } }
            val rho = HausdorffBoundsEstimator.directed(m, MeshSpatialIndex(m, 1), spacing, 1.0).coveringRadiusM
            var worst = 0.0
            repeat(20_000) {
                var u = r.nextDouble(); var w = r.nextDouble(); if (u + w > 1) { u = 1 - u; w = 1 - w }
                val p = t.a + (t.b - t.a) * u + (t.c - t.a) * w
                worst = maxOf(worst, samples.minOf { (it - p).norm() })
            }
            assertTrue("worst $worst > ρ $rho", worst <= rho + 1e-12)
            assertTrue(rho <= spacing / sqrt(3.0) + 1e-12)
        }
    }

    @Test fun unmatchedSamplesGiveNoBoundAndTheBudgetIsEnforced() {
        val a = gridTin(2, 0.0, 0.0, 10.0, 10.0, 5, jitter = 0.0) { _, _ -> 0.0 }
        val far = gridTin(2, 100.0, 0.0, 10.0, 10.0, 6, jitter = 0.0) { _, _ -> 0.0 }
        val d = HausdorffBoundsEstimator.directed(a, MeshSpatialIndex(far, 4), 1.0, 5.0)
        assertNull(d.lowerM); assertNull(d.upperM); assertTrue(d.unmatchedCount > 0)
        assertThrows(IllegalArgumentException::class.java) { HausdorffBoundsEstimator.directed(a, MeshSpatialIndex(a, 4), 0.001, 1.0, maxSamples = 1000) }
        val same = HausdorffBoundsEstimator.symmetric(a, a, 1.0, 1.0)
        assertEquals(0.0, same.lowerM!!, 1e-12) // lattice points lie on the mesh to rounding; assertTrue(same.upperM!! <= 1.0 / sqrt(3.0) + 1e-12)
        assertTrue(MeshPoint(0.0, 0.0, 0.0).x == 0.0)
    }
}
