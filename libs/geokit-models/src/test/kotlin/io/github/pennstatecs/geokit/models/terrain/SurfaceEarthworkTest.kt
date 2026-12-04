package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

/** Grid TIN over [x0, x0 + w] × [y0, y0 + h] with z = f(x, y); interior vertices jittered; diagonals optionally flipped. */
internal fun gridTin(n: Int, x0: Double, y0: Double, w: Double, h: Double, seed: Int, jitter: Double = 0.3, flip: Boolean = false,
                     f: (Double, Double) -> Double): TriangleMesh {
    val r = Random(seed)
    val v = DoubleArray((n + 1) * (n + 1) * 3)
    for (i in 0..n) for (j in 0..n) {
        val interior = jitter > 0 && i in 1 until n && j in 1 until n
        val x = x0 + w * (i + if (interior) r.nextDouble(-jitter, jitter) else 0.0) / n
        val y = y0 + h * (j + if (interior) r.nextDouble(-jitter, jitter) else 0.0) / n
        val k = 3 * (i * (n + 1) + j); v[k] = x; v[k + 1] = y; v[k + 2] = f(x - x0, y - y0)
    }
    val idx = ArrayList<Int>()
    for (i in 0 until n) for (j in 0 until n) {
        val a = i * (n + 1) + j; val b = (i + 1) * (n + 1) + j; val c = b + 1; val d = a + 1
        if (flip) idx += listOf(a, b, d, b, c, d) else idx += listOf(a, b, c, a, c, d)
    }
    return TriangleMesh(v, idx.toIntArray())
}

class TerrainAmbiguityTest {
    @Test fun singleOutsideAndMergedSharedEdges() {
        val m = gridTin(4, 0.0, 0.0, 40.0, 40.0, 1, jitter = 0.0) { _, _ -> 5.0 }
        val s = TerrainSurface(m, 2)
        assertTrue(s.elevationAt(500.0, 0.0) is TerrainElevation.Outside)
        // Exactly on a grid vertex: several faces hit at the same height; merged.
        val v = s.elevationAt(10.0, 10.0) as TerrainElevation.Single
        assertEquals(5.0, v.sample.elevationM, 0.0)
    }

    @Test fun stackedSurfacesAreReportedNotResolved() {
        val ground = gridTin(4, 0.0, 0.0, 40.0, 40.0, 1) { x, _ -> 100.0 + 0.01 * x }
        val deck = gridTin(2, 10.0, 0.0, 10.0, 40.0, 2, jitter = 0.0) { _, _ -> 108.0 }
        val both = TriangleMesh(ground.vertices() + deck.vertices(), ground.indices() + deck.indices().map { it + ground.vertexCount }.toIntArray())
        val s = TerrainSurface(both, 2)
        val e = s.elevationAt(15.0, 20.0) as TerrainElevation.Multiple
        assertEquals(2, e.samples.size)
        assertEquals(108.0, e.highest.elevationM, 1e-12); assertEquals(100.15, e.lowest.elevationM, 1e-9); assertEquals(7.85, e.spreadM, 1e-9)
        assertTrue(s.elevationAt(30.0, 20.0) is TerrainElevation.Single)
        // A deck vertex column at x = 15 is hit by several faces: a budget of 1 is exceeded and reported, not truncated.
        assertEquals(1, (s.elevationAt(15.0, 20.0, maxHits = 1) as TerrainElevation.HitLimitExceeded).maxHits)
        val v = TerrainValidation.of(both)
        // The deck shares no edge with the ground: edge checks cannot see it; the point query does.
        assertTrue(v.isSingleValuedByEdges)
    }

    @Test fun validationFindsFoldsNonManifoldEdgesAndWalls() {
        assertTrue(TerrainValidation.of(gridTin(5, 0.0, 0.0, 10.0, 10.0, 3) { x, y -> x + y }).isSingleValuedByEdges)
        // Fold: two faces on the same side of their shared edge (0-1).
        val fold = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 5.0, 5.0, 0.0, 5.0, 3.0, 1.0), intArrayOf(0, 1, 2, 1, 0, 3))
        assertEquals(1, TerrainValidation.of(fold).foldedEdges)
        val fan = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 5.0, 5.0, 0.0, 5.0, -5.0, 0.0, 5.0, 3.0, 1.0),
            intArrayOf(0, 1, 2, 0, 3, 1, 0, 1, 4))
        assertEquals(1, TerrainValidation.of(fan).nonManifoldEdges)
        val wall = TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 10.0, 0.0, 0.0, 5.0, 0.0, 3.0), intArrayOf(0, 1, 2))
        assertEquals(1, TerrainValidation.of(wall).verticalFaces); assertFalse(TerrainValidation.of(wall).isSingleValuedByEdges)
    }
}

class SurfaceEarthworkTest {
    @Test fun tiltedPlaneAgainstFlatGivesTheAnalyticWedges() {
        val flat = gridTin(1, 0.0, 0.0, 100.0, 100.0, 1, jitter = 0.0) { _, _ -> 10.0 }
        val tilt = gridTin(3, 0.0, 0.0, 100.0, 100.0, 2, jitter = 0.0, flip = true) { x, _ -> 10.0 + 0.1 * (x - 50.0) }
        val r = SurfaceEarthworks.between(flat, tilt)
        // existing − design = 0.1(50 − x): cut for x < 50, ∫ = 0.1·50²/2·100 = 12 500 m³ each side.
        assertEquals(12_500.0, r.cutM3, 1e-6); assertEquals(12_500.0, r.fillM3, 1e-6)
        assertEquals(5_000.0, r.cutAreaM2, 1e-6); assertEquals(5_000.0, r.fillAreaM2, 1e-6)
        assertEquals(10_000.0, r.overlapAreaM2, 1e-6); assertEquals(0.0, r.existingOnlyAreaM2, 1e-6); assertEquals(0.0, r.designOnlyAreaM2, 1e-6)
        assertTrue(r.surfacesSingleValued)
    }

    @Test fun agreesWithThePlaneMethodAndIsSymmetricUnderSwap() {
        val terrain = gridTin(12, 0.0, 0.0, 120.0, 80.0, 7) { x, y -> 50.0 + 3 * sin(x / 17) + 2 * sin(y / 11) }
        val plane = gridTin(1, -10.0, -10.0, 140.0, 100.0, 1, jitter = 0.0) { _, _ -> 50.5 }
        val r = SurfaceEarthworks.between(terrain, plane)
        val ref = Earthwork.againstElevation(terrain, 50.5)
        assertEquals(ref.cutM3, r.cutM3, 1e-7 * ref.cutM3); assertEquals(ref.fillM3, r.fillM3, 1e-7 * ref.fillM3)
        assertEquals(9_600.0, r.overlapAreaM2, 1e-6); assertEquals(140.0 * 100.0 - 9_600.0, r.designOnlyAreaM2, 1e-6)
        val swapped = SurfaceEarthworks.between(plane, terrain)
        assertEquals(r.cutM3, swapped.fillM3, 1e-7 * r.cutM3); assertEquals(r.fillM3, swapped.cutM3, 1e-7 * r.fillM3)
    }

    @Test fun twoIndependentTinsMatchFineGridIntegration() {
        val e = gridTin(15, 0.0, 0.0, 60.0, 60.0, 11) { x, y -> 20.0 + 1.5 * sin(x / 7) * sin(y / 9) }
        val d = gridTin(9, 0.0, 0.0, 60.0, 60.0, 12, flip = true) { x, y -> 20.0 + 0.02 * (x - 30) + 0.5 * sin(y / 5) }
        val r = SurfaceEarthworks.between(e, d)
        val se = TerrainSurface(e, 4); val sd = TerrainSurface(d, 4)
        val n = 600; val cell = 60.0 / n
        var cut = 0.0; var fill = 0.0
        for (i in 0 until n) for (j in 0 until n) {
            val x = (i + 0.5) * cell; val y = (j + 0.5) * cell
            val h = (se.elevationAt(x, y) as TerrainElevation.Single).sample.elevationM - (sd.elevationAt(x, y) as TerrainElevation.Single).sample.elevationM
            if (h > 0) cut += h * cell * cell else fill -= h * cell * cell
        }
        // Midpoint rule over a piecewise-linear difference with kinks: O(cell) at kinks, ≈1e-3 relative here.
        assertEquals(cut, r.cutM3, 3e-3 * cut); assertEquals(fill, r.fillM3, 3e-3 * fill)
        assertEquals(3_600.0, r.overlapAreaM2, 1e-6)
    }

    @Test fun projectedCoordinatesGiveTheSameVolumes() {
        val f = { x: Double, y: Double -> 300.0 + 2 * sin(x / 13) + sin(y / 8) }
        val g = { x: Double, y: Double -> 300.5 + 0.01 * x }
        val local = SurfaceEarthworks.between(gridTin(10, 0.0, 0.0, 50.0, 50.0, 3, f = f), gridTin(7, 0.0, 0.0, 50.0, 50.0, 4, f = g))
        val utm = SurfaceEarthworks.between(gridTin(10, 512_000.0, 4_456_000.0, 50.0, 50.0, 3, f = f), gridTin(7, 512_000.0, 4_456_000.0, 50.0, 50.0, 4, f = g))
        assertEquals(local.cutM3, utm.cutM3, 1e-6 * local.cutM3); assertEquals(local.fillM3, utm.fillM3, 1e-6 * local.fillM3)
    }

    @Test fun partialCoverageIsReported() {
        val e = gridTin(4, 0.0, 0.0, 40.0, 40.0, 1) { _, _ -> 1.0 }
        val d = gridTin(2, 0.0, 0.0, 20.0, 40.0, 2, jitter = 0.0) { _, _ -> 0.0 }
        val r = SurfaceEarthworks.between(e, d)
        assertEquals(800.0, r.overlapAreaM2, 1e-6); assertEquals(800.0, r.existingOnlyAreaM2, 1e-6)
        assertEquals(800.0, r.cutM3, 1e-6); assertEquals(0.0, r.fillM3, 0.0)
    }

    @Test fun planGridWorkIsBoundedForWidelyVaryingTriangleSizes() {
        // 20 000 triangles each covering the whole design extent: about 8 900 grid cells, each listing all of them, is
        // 1.8·10⁸ entries. Refused before allocation instead of overflowing or exhausting memory.
        val n = 20_000
        val v = DoubleArray(9 * n); val f = IntArray(3 * n) { it }
        for (k in 0 until n) {
            val d = k * 1e-3
            doubleArrayOf(0.0 + d, 0.0, 0.0, 1000.0, d, 0.0, 0.0, 1000.0 - d, 0.0).copyInto(v, 9 * k)
        }
        val design = io.github.pennstatecs.geokit.models.mesh.TriangleMesh(v, f)
        val existing = gridTin(4, 0.0, 0.0, 1000.0, 1000.0, seed = 1) { _, _ -> 1.0 }
        val e = org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { SurfaceEarthworks.between(existing, design) }
        org.junit.Assert.assertTrue(e.message!!.contains("plan-grid entries"))
    }
}
