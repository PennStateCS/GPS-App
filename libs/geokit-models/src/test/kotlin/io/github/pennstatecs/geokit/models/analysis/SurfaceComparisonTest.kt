package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SurfaceComparisonTest {
    // Unit square in z = 0 as two counter-clockwise triangles (normal +Z), offset to projected-like coordinates.
    private val ox = 500_000.0; private val oy = 4_500_000.0
    private val mesh = TriangleMesh(
        doubleArrayOf(ox, oy, 0.0, ox + 1, oy, 0.0, ox + 1, oy + 1, 0.0, ox, oy + 1, 0.0),
        intArrayOf(0, 1, 2, 0, 2, 3),
    )
    private val index = MeshSpatialIndex(mesh, 4)

    @Test fun signedDistanceAboveBelowAndAmbiguousOnEdges() {
        val above = SurfaceComparison.distance(index, MeshPoint(ox + 0.7, oy + 0.2, 0.05), 1.0)!!
        assertEquals(0.05, above.distance, 1e-9); assertEquals(0.05, above.signedDistance!!, 1e-9)
        val below = SurfaceComparison.distance(index, MeshPoint(ox + 0.7, oy + 0.2, -0.03), 1.0)!!
        assertEquals(-0.03, below.signedDistance!!, 1e-9)
        // Closest point on the shared diagonal: no sign is guessed.
        assertNull(SurfaceComparison.distance(index, MeshPoint(ox + 0.5, oy + 0.5, 0.1), 1.0)!!.signedDistance)
        // Beyond the boundary: closest point on an outer edge, unsigned only.
        val outside = SurfaceComparison.distance(index, MeshPoint(ox + 1.3, oy + 0.5, 0.4), 1.0)!!
        assertEquals(0.5, outside.distance, 1e-9); assertNull(outside.signedDistance)
        assertNull(SurfaceComparison.distance(index, MeshPoint(ox + 0.5, oy + 0.2, 5.0), 1.0))
    }

    @Test fun summaryStatistics() {
        val pts = listOf(0.01, -0.02, 0.03, 0.004, -0.001).mapIndexed { i, z -> MeshPoint(ox + 0.1 + 0.15 * i, oy + 0.05, z) } +
            MeshPoint(ox + 0.5, oy + 0.2, 9.0)  // unmatched within 1 m
        val s = SurfaceComparison.compare(index, pts, 1.0, tolerance = 0.015)
        assertEquals(5, s.matched); assertEquals(1, s.unmatched)
        assertEquals(3, s.withinTolerance)
        assertEquals(0.03, s.max!!, 1e-9)
        assertEquals(0.01, s.median!!, 1e-9)
        assertEquals(kotlin.math.sqrt((1e-4 + 4e-4 + 9e-4 + 1.6e-5 + 1e-6) / 5), s.rms!!, 1e-9)
        assertEquals((0.01 - 0.02 + 0.03 + 0.004 - 0.001) / 5, s.meanSigned!!, 1e-9)
        assertEquals(5, s.signedCount)
        val empty = SurfaceComparison.compare(index, emptyList(), 1.0, 0.01)
        assertNull(empty.rms); assertNull(empty.median)
        assertThrows(IllegalArgumentException::class.java) { SurfaceComparison.compare(index, pts, 1.0, -1.0) }
    }
}

class SurfaceComparisonSafetyTest {
    private val square = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 0.0)

    @Test fun triangleIndicesAlwaysReferToTheIndexedMesh() {
        // Same vertices, triangles listed in opposite order and opposite winding: a mesh/index mix-up would report the
        // wrong triangle and the wrong sign. The API takes the mesh from the index, so it cannot be mixed up.
        val a = TriangleMesh(square, intArrayOf(0, 1, 2, 0, 2, 3))
        val b = TriangleMesh(square, intArrayOf(0, 3, 2, 0, 2, 1))
        val ia = MeshSpatialIndex(a, 4); val ib = MeshSpatialIndex(b, 4)
        val p = MeshPoint(0.8, 0.1, 0.25)   // above triangle (0,1,2) of a == triangle 1 of b
        val da = SurfaceComparison.distance(ia, p, 1.0)!!; val db = SurfaceComparison.distance(ib, p, 1.0)!!
        assertEquals(0, da.triangleIndex); assertEquals(1, db.triangleIndex)
        assertEquals(0.25, da.signedDistance!!, 1e-12); assertEquals(-0.25, db.signedDistance!!, 1e-12)
        assertSame(a, ia.mesh)
    }

    @Test fun emptyDegenerateAndInvalidInputs() {
        val empty = MeshSpatialIndex(TriangleMesh(DoubleArray(0), IntArray(0)), 4)
        assertNull(SurfaceComparison.distance(empty, MeshPoint(0.0, 0.0, 0.0), 10.0))
        assertEquals(1, SurfaceComparison.compare(empty, listOf(MeshPoint(0.0, 0.0, 0.0)), 10.0, 0.1).unmatched)
        // Degenerate (collinear) triangle: unsigned distance only.
        val line = MeshSpatialIndex(TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 2.0, 0.0, 0.0), intArrayOf(0, 1, 2)), 4)
        val d = SurfaceComparison.distance(line, MeshPoint(1.0, 0.0, 0.5), 1.0)!!
        assertEquals(0.5, d.distance, 1e-12); assertNull(d.signedDistance)
        val idx = MeshSpatialIndex(TriangleMesh(square, intArrayOf(0, 1, 2)), 4)
        for (bad in doubleArrayOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { SurfaceComparison.distance(idx, MeshPoint(0.5, 0.2, 0.0), bad) }
            assertThrows(IllegalArgumentException::class.java) { SurfaceComparison.compare(idx, emptyList(), 1.0, bad) }
        }
        // A point exactly on the surface: distance 0, no sign.
        val on = SurfaceComparison.distance(idx, MeshPoint(0.7, 0.2, 0.0), 1.0)!!
        assertEquals(0.0, on.distance, 0.0); assertNull(on.signedDistance)
        // Boundary: searching exactly at the distance finds the point.
        assertEquals(0.5, SurfaceComparison.distance(idx, MeshPoint(0.7, 0.2, 0.5), 0.5)!!.distance, 1e-15)
    }
}
