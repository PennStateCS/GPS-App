package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.terrain.gridTin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshPartitioningTest {
    private val mesh = gridTin(60, 1000.0, 2000.0, 300.0, 120.0, seed = 3) { x, y -> 10 + 0.01 * x * y / 50 }   // 7200 triangles

    @Test fun everyTriangleIsOwnedOnceAndPartsAreBalanced() {
        val p = MeshPartitioning.medianSplit(mesh, 500)
        val seen = IntArray(mesh.triangleCount)
        for (part in p.partitions) {
            assertTrue(part.triangleCount in 1..500)
            for (t in part.triangles()) { seen[t]++; assertEquals(part.id, p.partitionOf(t)) }
            // Bounds are tight and contain every owned triangle.
            for (t in part.triangles()) for (v in mesh.triangle(t).let { listOf(it.a, it.b, it.c) }) {
                assertTrue(v.x >= part.bounds.min.x && v.x <= part.bounds.max.x && v.y >= part.bounds.min.y && v.y <= part.bounds.max.y)
            }
        }
        assertTrue(seen.all { it == 1 })
        // 7200 / 500 → between 15 and 2·7200/500 partitions; median halving of 7200 gives 16 parts of 450.
        assertEquals(16, p.partitions.size); assertTrue(p.partitions.all { it.triangleCount == 450 })
        // Splits are along the long (east) axis first and parts of a height field overlap only along split seams.
        assertTrue("overlap ${p.overlapVolumeFraction}", p.overlapVolumeFraction < 0.25)
    }

    @Test fun deterministicAndHandlesDegenerateInput() {
        val a = MeshPartitioning.medianSplit(mesh, 333); val b = MeshPartitioning.medianSplit(mesh, 333)
        assertEquals(a.partitions.size, b.partitions.size)
        for (i in a.partitions.indices) assertArrayEquals(a.partitions[i].triangles(), b.partitions[i].triangles())
        // All centroids identical (one triangle repeated): ties broken by index, still balanced.
        val same = io.github.pennstatecs.geokit.models.mesh.TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0), IntArray(3 * 100) { it % 3 })
        val s = MeshPartitioning.medianSplit(same, 10)
        assertEquals(16, s.partitions.size)   // 100 → 50 → 25 → 12/13 → 6/7
        assertTrue(s.partitions.all { it.triangleCount in 6..7 })
        assertEquals(1, MeshPartitioning.medianSplit(mesh, 1_000_000).partitions.size)
    }
}
