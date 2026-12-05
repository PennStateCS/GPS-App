package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPlacementTest {

    private fun coord(
        modelVerticalOffsetM: Double? = null,
        placementOrigin: String? = null
    ) = CoordinateEntity(
        id = "c1", name = "P", latitude = 1.0, longitude = 2.0, altitude = 0.0,
        timestamp = 0L, icon = "", color = 0,
        modelVerticalOffsetM = modelVerticalOffsetM,
        modelPlacementOrigin = placementOrigin
    )

    private fun model(defaultScale: Double = 1.0, defaultYawDeg: Double = 0.0) = ModelEntity(
        id = "m1", name = "M", fileName = "m.glb", filePath = "/m.glb",
        fileSize = 1L, dateAdded = 0L, defaultScale = defaultScale, defaultYawDeg = defaultYawDeg
    )

    private fun CoordinateEntity.withCanonical(c: CanonicalPlacement): CoordinateEntity {
        val k = c.toColumns()
        return copy(
            modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
            modelAdjScale = k.scale, modelAdjEusXM = k.eastUpSouthXM,
            modelAdjEusYM = k.eastUpSouthYM, modelAdjEusZM = k.eastUpSouthZM,
        )
    }

    @Test
    fun noModel_returnsIdentity() {
        val p = ModelPlacement.resolve(coord(), null)
        assertTrue(p.isIdentity)
    }

    @Test
    fun defaultsAreIdentity_forUnsetCoordinateAndDefaultModel() {
        val p = ModelPlacement.resolve(coord(), model())
        assertTrue("default placement must be identity so existing AR is unchanged", p.isIdentity)
    }

    @Test
    fun canonicalOverride_winsOverModelDefault() {
        val c = coord().withCanonical(CanonicalPlacement.fromResolved(ModelPlacement(scale = 3.0f)))
        val p = ModelPlacement.resolve(c, model(defaultScale = 2.0))
        assertEquals(3.0f, p.scale, 1e-6f)
        assertFalse(p.isIdentity)
    }

    @Test
    fun modelDefault_usedWhenNoCanonicalColumns() {
        val p = ModelPlacement.resolve(coord(), model(defaultScale = 2.0, defaultYawDeg = 45.0))
        assertEquals(2.0f, p.scale, 1e-6f)
        assertEquals(45.0f, p.yawDeg, 1e-6f)
    }

    @Test
    fun verticalOffset_makesNonIdentity() {
        val p = ModelPlacement.resolve(coord(modelVerticalOffsetM = 1.0), model())
        assertEquals(1.0f, p.verticalOffsetM, 1e-6f)
        assertFalse(p.isIdentity)
    }

    @Test
    fun placementOrigin_defaultsToCenter_whenNull() {
        // Existing coordinates (null modelPlacementOrigin) must keep the historical CENTER behavior.
        val p = ModelPlacement.resolve(coord(placementOrigin = null), model())
        assertEquals(ModelPlacementOrigin.CENTER, p.placementOrigin)
        assertTrue("CENTER default keeps existing placement identity", p.isIdentity)
    }

    @Test
    fun placementOrigin_parsedFromCoordinateOverride() {
        val p = ModelPlacement.resolve(coord(placementOrigin = "BOTTOM_CENTER"), model())
        assertEquals(ModelPlacementOrigin.BOTTOM_CENTER, p.placementOrigin)
    }

    @Test
    fun placementOrigin_unknownTokenFallsBackToCenter() {
        val p = ModelPlacement.resolve(coord(placementOrigin = "nonsense"), model())
        assertEquals(ModelPlacementOrigin.CENTER, p.placementOrigin)
    }

    // ── Canonical placement is authoritative (DB v19, Milestone B5) ─────────────────────────────

    @Test
    fun canonicalColumns_areAuthoritative_overModelDefault() {
        // Rotation / scale / move come from the quaternion, not the model default; the origin metadata
        // still comes from the retained anchoring column.
        val canonical = CanonicalPlacement.fromResolved(
            ModelPlacement(scale = 2.5f, yawDeg = 33f, moveEastM = 1.5f, moveNorthM = 0.5f))
        val c = coord(placementOrigin = "BOTTOM_CENTER").withCanonical(canonical)
        val p = ModelPlacement.resolve(c, model(defaultScale = 7.0))
        assertEquals("scale from the quaternion, not default 7", 2.5f, p.scale, 1e-4f)
        assertEquals(33f, p.yawDeg, 1e-3f)
        assertEquals(1.5f, p.moveEastM, 1e-4f)
        assertEquals(0.5f, p.moveNorthM, 1e-4f)
        assertEquals("origin metadata comes from the retained column",
            ModelPlacementOrigin.BOTTOM_CENTER, p.placementOrigin)
    }

    @Test
    fun canonicalReconstruction_reproducesTheSavedPlacement() {
        val input = ModelPlacement(scale = 1.75f, yawDeg = 42f, pitchDeg = 3f, rollDeg = -2f,
            moveEastM = 0.9f, moveNorthM = -1.2f, moveUpM = 0.3f)
        val p = ModelPlacement.resolve(coord().withCanonical(CanonicalPlacement.fromResolved(input)), model())
        assertEquals(input.scale, p.scale, 1e-4f)
        assertEquals(input.yawDeg, p.yawDeg, 1e-3f)
        assertEquals(input.pitchDeg, p.pitchDeg, 1e-3f)
        assertEquals(input.rollDeg, p.rollDeg, 1e-3f)
        assertEquals(input.moveEastM, p.moveEastM, 1e-4f)
        assertEquals(input.moveNorthM, p.moveNorthM, 1e-4f)
        assertEquals(input.moveUpM, p.moveUpM, 1e-4f)
    }

    @Test
    fun invalidCanonicalColumns_fallBackToModelDefault() {
        // A torn/invalid canonical record is never silently reinterpreted; the display resolver uses the
        // model default (the renderer surfaces the fault instead; see ResolvedPlacement.resolve).
        val torn = coord().copy(modelQuatW = 1.0) // 1/8 columns written
        val p = ModelPlacement.resolve(torn, model(defaultScale = 2.0, defaultYawDeg = 15.0))
        assertEquals(2.0f, p.scale, 1e-6f)
        assertEquals(15.0f, p.yawDeg, 1e-6f)
    }
}
