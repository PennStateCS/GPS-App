package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.*
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class ModelCoordinateResolutionTest {
    private val anchor = LocalEnu(40.0, -76.0, 300.0)
    private val bounds = ModelBounds.fromMinMax(-1f,-2f,-3f,3f,4f,5f)
    private fun adapter(matrix: FloatArray, survey: LocalEnu = anchor) =
        ModelCoordinateResolution("v1", "site", matrix, anchor, survey)

    @Test fun authoredAxesAndMovementResolveToEnu() {
        val p = ModelPlacement(placementOrigin = ModelPlacementOrigin.ORIGIN,
            moveEastM = 10f, moveNorthM = 20f, moveUpM = 30f)
        val r = adapter(ResolvedModelTransform(bounds,p,1f).correctionMatrix())
        val q = r.resolve(MeshPoint(1.0,2.0,3.0))
        assertEquals(9.0,q.eastM,1e-6)
        assertEquals(23.0,q.northM,1e-6)
        assertEquals(32.0,q.upM,1e-6)
    }

    @Test fun matchesResolvedPlacementWithRotationScaleAndOrigin() {
        val p = ModelPlacement(scale=2f,yawDeg=25f,pitchDeg=12f,rollDeg=-7f,
            placementOrigin=ModelPlacementOrigin.BOTTOM_CENTER,verticalOffsetM=1f,
            moveEastM=3f,moveUpM=2f,moveNorthM=4f)
        val transform = ResolvedModelTransform(bounds,p,1.5f)
        val matrix = transform.correctionMatrix()
        val r = adapter(matrix)
        val expected = transform.toAnchor(Vec3(1f,2f,3f))
        matrix.fill(0f) // snapshot must not alias renderer state
        val actual = r.resolve(MeshPoint(1.0,2.0,3.0))
        assertEquals(expected.x.toDouble(),actual.eastM,1e-5)
        assertEquals(-expected.z.toDouble(),actual.northM,1e-5)
        assertEquals(expected.y.toDouble(),actual.upM,1e-5)
    }

    @Test fun differentTangentOriginIncludesHeightAndCurvature() {
        val survey = LocalEnu(40.01,-76.02,250.0)
        val transform = ResolvedModelTransform(bounds,
            ModelPlacement(placementOrigin=ModelPlacementOrigin.ORIGIN),1f)
        val r = adapter(transform.correctionMatrix(),survey)
        val zero = r.resolve(MeshPoint(0.0,0.0,0.0))
        val expected = survey.toEnu(40.0,-76.0,300.0)
        assertEquals(expected[0],zero.eastM,1e-6)
        assertEquals(expected[1],zero.northM,1e-6)
        assertEquals(expected[2],zero.upM,1e-6)
        val point = r.resolve(MeshPoint(-100.0,0.0,0.0))
        val geo = anchor.toGeodetic(100.0,0.0,0.0)
        val shifted = survey.toEnu(geo.latDeg,geo.lonDeg,geo.heightM)
        assertEquals(shifted[0],point.eastM,1e-6)
        assertEquals(shifted[1],point.northM,1e-6)
        assertEquals(shifted[2],point.upM,1e-6)
    }

    @Test fun rejectsInvalidMatrices() {
        val valid = ResolvedModelTransform(bounds,ModelPlacement(),1f).correctionMatrix()
        for (bad in listOf(FloatArray(16),valid.copyOf().apply { this[3]=1f },
            valid.copyOf().apply { this[0]=Float.NaN })) {
            try { adapter(bad); fail("Expected invalid matrix") }
            catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun footprintResolvesAllEightLocalBoxCornersOrIsEmpty() {
        val matrix = ResolvedModelTransform(bounds, ModelPlacement(placementOrigin = ModelPlacementOrigin.ORIGIN,
            yawDeg = 30f, moveEastM = 5f), 1f).correctionMatrix()
        assertTrue(adapter(matrix).footprint().isEmpty())
        val box = io.github.pennstatecs.geokit.models.mesh.MeshBox(MeshPoint(-1.0, -2.0, -3.0), MeshPoint(3.0, 4.0, 5.0))
        val r = ModelCoordinateResolution("v1", "site", matrix, anchor, anchor, box)
        val footprint = r.footprint()
        assertEquals(8, footprint.size)
        val expected = listOf(-1.0, 3.0).flatMap { x -> listOf(-2.0, 4.0).flatMap { y -> listOf(-3.0, 5.0).map { z ->
            r.resolve(MeshPoint(x, y, z)) } } }
        // Same set of corners, independent of enumeration order.
        for (e in expected) assertTrue(footprint.any { f ->
            kotlin.math.abs(f.eastM - e.eastM) < 1e-9 && kotlin.math.abs(f.northM - e.northM) < 1e-9 &&
                kotlin.math.abs(f.upM - e.upM) < 1e-9 })
    }
}
