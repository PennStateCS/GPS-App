package app.surrealar.ui.openinar.placement

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.FileType
import app.surrealar.domain.model.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone B5.2: the write path makes the canonical columns authoritative. [withCanonicalFromScalars]
 * freezes a coordinate's current scalar pose + model defaults into the eight canonical columns, and
 * [withPlacementCleared] drops every placement column on unlink.
 */
class CanonicalPlacementWriteTest {

    private fun coord(
        modelId: String? = "m1",
        modelScale: Double? = null, modelYawDeg: Double? = null, modelPitchDeg: Double? = null,
        modelMoveEastM: Double? = null, modelMoveNorthM: Double? = null, modelMoveUpM: Double? = null,
        quatW: Double? = null, quatX: Double? = null, quatY: Double? = null, quatZ: Double? = null,
        adjScale: Double? = null, eusX: Double? = null, eusY: Double? = null, eusZ: Double? = null,
    ) = Coordinate(
        id = "c1", name = "P", latitude = 1.0, longitude = 2.0, altitude = 0.0, timestamp = 0L,
        icon = "", color = 0, modelId = modelId,
        modelScale = modelScale, modelYawDeg = modelYawDeg, modelPitchDeg = modelPitchDeg,
        modelMoveEastM = modelMoveEastM, modelMoveNorthM = modelMoveNorthM, modelMoveUpM = modelMoveUpM,
        modelQuatW = quatW, modelQuatX = quatX, modelQuatY = quatY, modelQuatZ = quatZ,
        modelAdjScale = adjScale, modelAdjEusXM = eusX, modelAdjEusYM = eusY, modelAdjEusZM = eusZ,
    )

    private fun model(defaultScale: Double = 1.0, defaultYawDeg: Double = 0.0) = Model(
        id = "m1", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1L, dateAdded = 0L,
        fileType = FileType.MESH_MODEL, defaultScale = defaultScale, defaultYawDeg = defaultYawDeg,
    )

    private fun present(c: Coordinate): CanonicalPlacement {
        val state = CanonicalPlacement.readColumns(
            c.modelQuatW, c.modelQuatX, c.modelQuatY, c.modelQuatZ,
            c.modelAdjScale, c.modelAdjEusXM, c.modelAdjEusYM, c.modelAdjEusZM,
        )
        assertTrue("expected Present, was $state", state is CanonicalPlacement.ColumnState.Present)
        return (state as CanonicalPlacement.ColumnState.Present).placement
    }

    @Test
    fun freezesScalarPoseIntoCanonicalColumns() {
        val frozen = coord(modelScale = 2.5, modelYawDeg = 30.0, modelMoveEastM = 1.0)
            .withCanonicalFromScalars(model())
        val p = present(frozen)
        assertEquals(2.5, p.scale, 0.0)
        assertEquals(30.0, p.displayEulerDeg().first, 1e-6)
        assertEquals(1.0, p.translation.x, 1e-9)   // east -> EUS +X
        assertEquals(0.0, p.translation.y, 1e-9)
        assertEquals(0.0, p.translation.z, 1e-9)
        // The scalar mirror is left intact (transitional until the v19 drop).
        assertEquals(2.5, frozen.modelScale!!, 0.0)
    }

    @Test
    fun assignment_freezesModelDefault_soLaterDefaultEditDoesNotShiftIt() {
        // §13: a bare assignment (no per-coordinate overrides) freezes the model's current default pose.
        val placed = coord().withCanonicalFromScalars(model(defaultScale = 2.0, defaultYawDeg = 45.0))
        val p = present(placed)
        assertEquals(2.0, p.scale, 0.0)
        assertEquals(45.0, p.displayEulerDeg().first, 1e-6)
        // Editing the shared model default afterwards does not touch the already-frozen columns: the
        // placed coordinate still carries scale 2.0 / yaw 45, independent of the new default.
        assertEquals(2.0, placed.modelAdjScale!!, 0.0)
        assertEquals(present(placed).scale, 2.0, 0.0)
    }

    @Test
    fun staleCanonicalIsOverwrittenFromNewScalars() {
        // A coordinate carrying an identity canonical but a fresh yaw=90 scalar edit: the refreeze must
        // yield yaw 90, not keep the stale identity.
        val k = CanonicalPlacement.IDENTITY.toColumns()
        val edited = coord(
            modelYawDeg = 90.0,
            quatW = k.quatW, quatX = k.quatX, quatY = k.quatY, quatZ = k.quatZ,
            adjScale = k.scale, eusX = k.eastUpSouthXM, eusY = k.eastUpSouthYM, eusZ = k.eastUpSouthZM,
        ).withCanonicalFromScalars(model())
        assertEquals(90.0, present(edited).displayEulerDeg().first, 1e-6)
    }

    @Test
    fun nullModel_clearsEveryPlacementColumn() {
        val cleared = coord(modelScale = 3.0, modelYawDeg = 10.0, modelMoveEastM = 2.0)
            .withCanonicalFromScalars(null)
        assertNoPlacement(cleared)
    }

    @Test
    fun withPlacementCleared_nullsScalarAndCanonicalColumns() {
        val stale = coord(
            modelScale = 3.0, modelYawDeg = 10.0, modelPitchDeg = 5.0,
            modelMoveEastM = 2.0, modelMoveNorthM = -1.0, modelMoveUpM = 0.5,
            quatW = 1.0, quatX = 0.0, quatY = 0.0, quatZ = 0.0,
            adjScale = 1.0, eusX = 0.0, eusY = 0.0, eusZ = 0.0,
        )
        assertNoPlacement(stale.withPlacementCleared())
    }

    private fun assertNoPlacement(c: Coordinate) {
        assertNull(c.modelScale); assertNull(c.modelYawDeg); assertNull(c.modelPitchDeg); assertNull(c.modelRollDeg)
        assertNull(c.modelVerticalOffsetM)
        assertNull(c.modelOriginOffsetXM); assertNull(c.modelOriginOffsetYM); assertNull(c.modelOriginOffsetZM)
        assertNull(c.modelMoveEastM); assertNull(c.modelMoveNorthM); assertNull(c.modelMoveUpM)
        assertNull(c.modelQuatW); assertNull(c.modelQuatX); assertNull(c.modelQuatY); assertNull(c.modelQuatZ)
        assertNull(c.modelAdjScale); assertNull(c.modelAdjEusXM); assertNull(c.modelAdjEusYM); assertNull(c.modelAdjEusZM)
        assertTrue(
            CanonicalPlacement.readColumns(
                c.modelQuatW, c.modelQuatX, c.modelQuatY, c.modelQuatZ,
                c.modelAdjScale, c.modelAdjEusXM, c.modelAdjEusYM, c.modelAdjEusZM,
            ) is CanonicalPlacement.ColumnState.Absent
        )
    }
}
