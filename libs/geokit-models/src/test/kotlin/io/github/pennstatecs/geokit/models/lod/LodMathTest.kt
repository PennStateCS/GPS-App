package io.github.pennstatecs.geokit.models.lod

import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.terrain.gridTin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class LodMathTest {
    private val view = LodView(60.0, 1080.0)   // H / (2 tan 30°) = 935.307 px per radian

    @Test fun screenSpaceErrorAndSwitchDistanceAreInverse() {
        assertEquals(1080 / (2 * Math.tan(Math.PI / 6)), view.pixelsPerRadian, 1e-12)
        val e = 0.05; val d = LodMath.switchDistanceM(e, 2.0, view)
        assertEquals(2.0, LodMath.screenSpaceErrorPx(e, d, view), 1e-12)
        assertEquals(e * 935.3074360871938 / 2, d, 1e-9)          // ≈ 23.38 m
        assertEquals(Double.POSITIVE_INFINITY, LodMath.screenSpaceErrorPx(e, 0.0, view), 0.0)
        assertEquals(0.0, LodMath.screenSpaceErrorPx(0.0, 0.0, view), 0.0)
        // Small-angle check: a sphere of radius ε at distance d subtends 2·asin(ε/d); its pixel height ≈ 2ε·ppr/d.
        val px = 2 * Math.asin(0.05 / 100) * view.pixelsPerRadian
        assertEquals(px, 2 * LodMath.screenSpaceErrorPx(0.05, 100.0, view), 1e-6 * px)
    }

    @Test fun selectionPicksTheCoarsestAcceptableLevelWithHysteresis() {
        val levels = doubleArrayOf(0.0, 0.01, 0.1, 1.0)
        assertEquals(0, LodMath.select(levels, 1.0, view, 2.0))
        assertEquals(1, LodMath.select(levels, 5.0, view, 2.0))       // 0.01 m at 5 m: 1.87 px
        assertEquals(3, LodMath.select(levels, 1000.0, view, 2.0))
        // At exactly the 0.1 m switch distance, a viewer on level 1 stays there with 10 % hysteresis.
        val d = LodMath.switchDistanceM(0.1, 2.0, view)
        assertEquals(2, LodMath.select(levels, d, view, 2.0))
        assertEquals(1, LodMath.select(levels, d, view, 2.0, previous = 1, hysteresis = 0.1))
        assertEquals(2, LodMath.select(levels, d / 0.9 * 1.0001, view, 2.0, previous = 1, hysteresis = 0.1))
    }

    @Test fun distanceToBoundsIsZeroInsideAndEuclideanOutside() {
        val b = MeshBox(MeshPoint(0.0, 0.0, 0.0), MeshPoint(10.0, 10.0, 10.0))
        assertEquals(0.0, LodMath.distanceToBounds(MeshPoint(5.0, 5.0, 5.0), b), 0.0)
        assertEquals(5.0, LodMath.distanceToBounds(MeshPoint(13.0, 14.0, 5.0), b), 1e-12)
    }

    @Test fun geometricErrorBoundCoversTheTrueDeviation() {
        // A wavy surface and its flat simplification: the true symmetric Hausdorff distance is at most the 0.2 m amplitude.
        val full = gridTin(40, 0.0, 0.0, 40.0, 40.0, seed = 1, jitter = 0.0) { x, y -> 0.2 * sin(x) * sin(y) }
        val flat = gridTin(1, 0.0, 0.0, 40.0, 40.0, seed = 1, jitter = 0.0) { _, _ -> 0.0 }
        val bound = LodMath.geometricErrorBoundM(full, flat, 0.25, 2.0)!!
        val maxVertexDeviation = (0 until full.vertexCount).maxOf { kotlin.math.abs(full.vertex(it).z) }
        assertTrue("bound $bound vs $maxVertexDeviation", bound >= maxVertexDeviation && bound <= 0.2 + 0.25)
        assertNull(LodMath.geometricErrorBoundM(full, flat, 0.25, 0.05))
    }
}
