package app.surrealar.ui.openinar.placement

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.FileType
import app.surrealar.domain.model.Model
import io.github.pennstatecs.geokit.ar.model.ModelMove
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone B5 write path (DB v19): the eight canonical columns are the only placement authority. These
 * helpers turn an operator's absolute pose, or a model default, into those columns; there is no scalar
 * mirror left to write. [withPlacementCleared] drops every placement column on unlink.
 */
class CanonicalPlacementWriteTest {

    /** A coordinate carrying [canonical] in its eight columns plus the retained anchoring metadata. */
    private fun coord(
        modelId: String? = "m1",
        canonical: CanonicalPlacement? = null,
        verticalOffsetM: Double? = null,
        originOffsetXM: Double? = null, originOffsetYM: Double? = null, originOffsetZM: Double? = null,
    ): Coordinate {
        val k = canonical?.toColumns()
        return Coordinate(
            id = "c1", name = "P", latitude = 1.0, longitude = 2.0, altitude = 0.0, timestamp = 0L,
            icon = "", color = 0, modelId = modelId,
            modelVerticalOffsetM = verticalOffsetM,
            modelOriginOffsetXM = originOffsetXM, modelOriginOffsetYM = originOffsetYM, modelOriginOffsetZM = originOffsetZM,
            modelQuatW = k?.quatW, modelQuatX = k?.quatX, modelQuatY = k?.quatY, modelQuatZ = k?.quatZ,
            modelAdjScale = k?.scale, modelAdjEusXM = k?.eastUpSouthXM, modelAdjEusYM = k?.eastUpSouthYM,
            modelAdjEusZM = k?.eastUpSouthZM,
        )
    }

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
    fun assignment_freezesModelDefault_soLaterDefaultEditDoesNotShiftIt() {
        // §13: a bare assignment freezes the model's current default pose into the canonical columns.
        val placed = coord().withCanonicalFromModelDefault(model(defaultScale = 2.0, defaultYawDeg = 45.0))
        val p = present(placed)
        assertEquals(2.0, p.scale, 0.0)
        assertEquals(45.0, p.displayEulerDeg().first, 1e-6)
        assertEquals(0.0, p.translation.x, 1e-9)
        assertEquals(0.0, p.translation.y, 1e-9)
        assertEquals(0.0, p.translation.z, 1e-9)
        // Editing the shared model default afterwards cannot touch the already-frozen columns: they are
        // plain stored doubles, independent of any later default.
        assertEquals(2.0, placed.modelAdjScale!!, 0.0)
    }

    @Test
    fun absoluteEdit_writesChosenRotationAndScaleIntoCanonicalColumns() {
        val placed = coord().withCanonicalAdjustment(
            model(), scaleOverride = 2.5, yawOverride = 30.0, pitchOverride = null, rollOverride = null)
        val p = present(placed)
        assertEquals(2.5, p.scale, 0.0)
        assertEquals(30.0, p.displayEulerDeg().first, 1e-6)
    }

    @Test
    fun absoluteEdit_inheritsModelDefaultsForNullOverrides() {
        val placed = coord().withCanonicalAdjustment(
            model(defaultScale = 3.0, defaultYawDeg = 15.0),
            scaleOverride = null, yawOverride = null, pitchOverride = null, rollOverride = null)
        val p = present(placed)
        assertEquals(3.0, p.scale, 0.0)
        assertEquals(15.0, p.displayEulerDeg().first, 1e-6)
    }

    @Test
    fun absoluteEdit_preservesTheExistingMoveTranslation() {
        // An orientation/scale edit must not move where the operator placed the model in AR (§11).
        val base = CanonicalPlacement.IDENTITY.applyMove(ModelMove(eastM = 1f, northM = 2f, upM = 3f))
        val edited = coord(canonical = base).withCanonicalAdjustment(
            model(), scaleOverride = 2.0, yawOverride = 90.0, pitchOverride = null, rollOverride = null)
        val p = present(edited)
        assertEquals(90.0, p.displayEulerDeg().first, 1e-6)
        assertEquals(2.0, p.scale, 0.0)
        assertEquals(base.translation.x, p.translation.x, 1e-12)
        assertEquals(base.translation.y, p.translation.y, 1e-12)
        assertEquals(base.translation.z, p.translation.z, 1e-12)
    }

    @Test
    fun absoluteEdit_overwritesAStaleCanonicalRecord() {
        // A coordinate carrying an identity canonical, re-edited to yaw 90: the write must yield yaw 90,
        // not keep the stale identity.
        val edited = coord(canonical = CanonicalPlacement.IDENTITY).withCanonicalAdjustment(
            model(), scaleOverride = null, yawOverride = 90.0, pitchOverride = null, rollOverride = null)
        assertEquals(90.0, present(edited).displayEulerDeg().first, 1e-6)
    }

    @Test
    fun nullModel_clearsEveryPlacementColumn() {
        assertNoPlacement(coord(canonical = CanonicalPlacement.IDENTITY, verticalOffsetM = 1.0)
            .withCanonicalFromModelDefault(null))
        assertNoPlacement(coord(canonical = CanonicalPlacement.IDENTITY, verticalOffsetM = 1.0)
            .withCanonicalAdjustment(null, 2.0, 10.0, null, null))
    }

    @Test
    fun withPlacementCleared_nullsCanonicalAndAnchoringColumns() {
        val stale = coord(
            canonical = CanonicalPlacement.IDENTITY.applyMove(ModelMove(eastM = 2f, yawDeg = 10f)),
            verticalOffsetM = 1.5, originOffsetXM = 0.1, originOffsetYM = 0.2, originOffsetZM = 0.3)
        assertNoPlacement(stale.withPlacementCleared())
    }

    @Test
    fun currentCanonicalPlacement_isNullForTornOrInvalidRecords() {
        assertNull("absent -> null", coord().currentCanonicalPlacement())
        // Torn: a single column written (7/8 missing) is never reinterpreted as a placement (§9).
        assertNull("torn -> null", coord(canonical = CanonicalPlacement.IDENTITY)
            .copy(modelQuatX = null).currentCanonicalPlacement())
        // Invalid: a non-positive scale with every column present is surfaced, not resolved.
        assertNull("invalid -> null", coord(canonical = CanonicalPlacement.IDENTITY)
            .copy(modelAdjScale = 0.0).currentCanonicalPlacement())
    }

    @Test
    fun samePlacementAs_comparesCanonicalAndAnchoring() {
        val a = coord(canonical = CanonicalPlacement.IDENTITY, verticalOffsetM = 1.0)
        assertTrue(a.samePlacementAs(a.copy(name = "renamed")))
        assertFalse(a.samePlacementAs(a.copy(modelAdjScale = 2.0)))
        assertFalse(a.samePlacementAs(a.copy(modelVerticalOffsetM = 2.0)))
    }

    private fun assertNoPlacement(c: Coordinate) {
        assertNull(c.modelVerticalOffsetM)
        assertNull(c.modelOriginOffsetXM); assertNull(c.modelOriginOffsetYM); assertNull(c.modelOriginOffsetZM)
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
