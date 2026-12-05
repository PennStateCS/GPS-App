package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.terrain.TerrainValidation
import io.github.pennstatecs.geokit.models.terrain.gridTin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

class MeshTilingTest {
    private fun area(m: TriangleMesh) = (0 until m.triangleCount).sumOf { m.triangle(it).area() }
    private fun planArea(m: TriangleMesh) = (0 until m.triangleCount).sumOf {
        val t = m.triangle(it); abs((t.b.x - t.a.x) * (t.c.y - t.a.y) - (t.b.y - t.a.y) * (t.c.x - t.a.x)) / 2
    }

    @Test fun clippingPreservesAreaAndKeepsPiecesInTheirCells() {
        for (offset in listOf(0.0, 4.5e6)) {
            val mesh = gridTin(17, 512_000.0 * (offset / 4.5e6), offset, 230.0, 170.0, 3) { x, y -> 300.0 + 4 * sin(x / 23) + 3 * sin(y / 17) }
            val tiling = MeshTiling.build(mesh, 50.0, TilingMode.CLIP, gridOriginX = 7.0, gridOriginY = -3.0)
            val total = tiling.tiles.sumOf { area(it.mesh) }; val plan = tiling.tiles.sumOf { planArea(it.mesh) }
            assertEquals(area(mesh), total, 1e-9 * area(mesh)); assertEquals(230.0 * 170.0, plan, 1e-9 * plan)
            for (t in tiling.tiles) {
                val m = t.mesh
                for (k in 0 until m.vertexCount) {
                    val p = m.vertex(k)
                    // Local coordinates are tile-sized, and the absolute point lies in its cell (to rounding).
                    assertTrue(abs(p.x) <= 25.0 + 1e-9 && abs(p.y) <= 25.0 + 1e-9)
                    val x = t.origin.x + p.x; val y = t.origin.y + p.y
                    assertTrue(x >= t.cell.min.x - 1e-7 && x <= t.cell.max.x + 1e-7 && y >= t.cell.min.y - 1e-7 && y <= t.cell.max.y + 1e-7)
                }
                // Each piece lies on its source triangle's plane.
                val src = t.sourceTriangles()
                for (q in 0 until m.triangleCount) {
                    val s = mesh.triangle(src[q]); val n = s.normal()!!
                    val piece = m.triangle(q)
                    for (p in listOf(piece.a, piece.b, piece.c)) {
                        val abs = MeshPoint(t.origin.x + p.x, t.origin.y + p.y, p.z)
                        assertEquals(0.0, (abs - s.a).dot(n), 1e-7)
                    }
                }
                // Welded within the tile: a clipped grid terrain stays an edge-manifold, single-valued surface.
                assertTrue(TerrainValidation.of(m).isSingleValuedByEdges)
            }
        }
    }

    @Test fun boundaryVerticesAgreeAcrossNeighbouringTiles() {
        val mesh = gridTin(9, 0.0, 0.0, 90.0, 90.0, 5) { x, y -> x * 0.1 + y * 0.05 }
        val tiling = MeshTiling.build(mesh, 30.0, TilingMode.CLIP)
        val left = tiling.tile(TileKey(0, 1))!!; val right = tiling.tile(TileKey(1, 1))!!
        fun onX30(t: MeshTile) = (0 until t.mesh.vertexCount).map { t.mesh.vertex(it) }.map { MeshPoint(t.origin.x + it.x, t.origin.y + it.y, it.z) }
            .filter { abs(it.x - 30.0) < 1e-9 }.sortedBy { it.y }
        val a = onX30(left); val b = onX30(right)
        assertEquals(a.size, b.size); assertTrue(a.size >= 2)
        for (k in a.indices) { assertEquals(a[k].y, b[k].y, 1e-9); assertEquals(a[k].z, b[k].z, 1e-9) }
    }

    @Test fun centroidModeAssignsEveryTriangleOnce() {
        val mesh = gridTin(12, -40.0, -40.0, 80.0, 80.0, 6) { _, _ -> 1.0 }
        val tiling = MeshTiling.build(mesh, 20.0, TilingMode.BY_CENTROID)
        val seen = tiling.tiles.flatMap { it.sourceTriangles().toList() }.sorted()
        assertEquals((0 until mesh.triangleCount).toList(), seen)
        for (t in tiling.tiles) for (s in t.sourceTriangles()) {
            val tri = mesh.triangle(s); val c = (tri.a + tri.b + tri.c) * (1.0 / 3)
            assertEquals(t.key, tiling.keyFor(c.x, c.y))
        }
    }

    @Test fun keysNeighbourhoodsAndLimits() {
        val mesh = gridTin(4, -10.0, -10.0, 20.0, 20.0, 7) { _, _ -> 0.0 }
        val tiling = MeshTiling.build(mesh, 10.0, TilingMode.CLIP)
        assertEquals(TileKey(-1, -1), tiling.keyFor(-0.5, -0.0001)); assertEquals(TileKey(0, 0), tiling.keyFor(0.0, 0.0))
        assertEquals(listOf(TileKey(-1, -1), TileKey(0, -1), TileKey(-1, 0), TileKey(0, 0)), tiling.tiles.map { it.key })
        assertEquals(4, tiling.neighbourhood(TileKey(0, 0)).size); assertEquals(1, tiling.neighbourhood(TileKey(0, 0), 0).size)
        assertThrows(IllegalArgumentException::class.java) { MeshTiling.build(mesh, 0.01, TilingMode.CLIP, maxTiles = 100) }
        assertThrows(IllegalArgumentException::class.java) { MeshTiling.build(mesh, 0.0, TilingMode.CLIP) }
    }

    @Test fun clippingWorkIsBoundedForALongDiagonalSliver() {
        // A 100 km diagonal sliver: its bounding box spans 10¹⁰ cells of 1 m but it touches only about 2·10⁵ of them.
        // Without a work bound every empty box cell would be clipped (no tile is created, so maxTiles never triggers).
        val sliver = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 100_000.0, 100_000.0, 0.0, 100_000.0, 100_000.001, 0.0), intArrayOf(0, 1, 2))
        val start = System.nanoTime()
        val e = assertThrows(IllegalArgumentException::class.java) { MeshTiling.build(sliver, 1.0, TilingMode.CLIP) }
        assertTrue(e.message!!.contains("visit"))
        assertTrue("took ${(System.nanoTime() - start) / 1e6} ms", System.nanoTime() - start < 5_000_000_000L)
        // Centroid mode does no clipping and is unaffected; a coarse grid clips within budget.
        assertEquals(1, MeshTiling.build(sliver, 1.0, TilingMode.BY_CENTROID).tiles.size)
        assertTrue(MeshTiling.build(sliver, 1_000.0, TilingMode.CLIP).tiles.size in 100..300)
    }
}
