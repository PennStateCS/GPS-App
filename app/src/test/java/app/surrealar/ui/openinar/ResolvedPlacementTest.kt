package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.ResolvedPlacement
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ResolvedModelTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Milestone B5: the render-path [ResolvedPlacement.resolve] and the renderer's direct canonical
 * consumption.
 *
 * The decisive regression guard is [cutover_matrixEqualsHistoricalRenderer]: the correction matrix the
 * production path builds for a canonical-stored entity ([ResolvedPlacement.resolve] →
 * [ResolvedPlacement.correctionMatrix]) lands every model point on the historical renderer matrix
 * ([ResolvedModelTransform.correctionMatrix], itself pinned to android.opengl.Matrix by
 * ModelTransformGoldenTest), over the whole fixture grid — so the canonical-only storage changes nothing
 * a model-point lands on. The remaining tests pin the §9 states (absent → model default, torn/invalid →
 * not renderable).
 */
class ResolvedPlacementTest {

    private val bounds = listOf(
        ModelBounds.fromCenterHalfExtent(0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f),
        ModelBounds.fromMinMax(43.56f, 132.13f, -72.29f, 52.74f, 137.16f, -64.15f),
        ModelBounds.fromCenterHalfExtent(-1200f, 30f, 850f, 300f, 40f, 250f),
    )

    // Canonical placement (DB v19) is the only stored adjustment; the superseded scalar columns are gone.
    // Anchoring metadata (vertical/origin offsets, origin preset) is still carried on the coordinate.
    private fun coord(
        modelVerticalOffsetM: Double? = null,
        originX: Double? = null, originY: Double? = null, originZ: Double? = null,
        placementOrigin: String? = null,
    ) = CoordinateEntity(
        id = "c1", name = "P", latitude = 1.0, longitude = 2.0, altitude = 0.0, timestamp = 0L, icon = "", color = 0,
        modelVerticalOffsetM = modelVerticalOffsetM, modelOriginOffsetXM = originX, modelOriginOffsetYM = originY,
        modelOriginOffsetZM = originZ, modelPlacementOrigin = placementOrigin,
    )

    private fun model(defaultScale: Double = 1.0, defaultYawDeg: Double = 0.0) = ModelEntity(
        id = "m1", name = "M", fileName = "m.glb", filePath = "/m.glb",
        fileSize = 1L, dateAdded = 0L, defaultScale = defaultScale, defaultYawDeg = defaultYawDeg,
    )

    private fun CoordinateEntity.withCanonical(c: CanonicalPlacement): CoordinateEntity {
        val k = c.toColumns()
        return copy(
            modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
            modelAdjScale = k.scale, modelAdjEusXM = k.eastUpSouthXM,
            modelAdjEusYM = k.eastUpSouthYM, modelAdjEusZM = k.eastUpSouthZM,
        )
    }

    private fun assertMatrixEquals(expected: FloatArray, actual: FloatArray, msg: String) {
        for (i in 0 until 16) {
            val scale = maxOf(1.0, abs(expected[i].toDouble()))
            assertTrue("$msg element $i: expected=${expected[i]} actual=${actual[i]}",
                abs(expected[i].toDouble() - actual[i].toDouble()) / scale <= 1e-3)
        }
    }

    @Test
    fun noModel_isIdentityAndRenderable() {
        val r = ResolvedPlacement.resolve(coord(), null)
        assertTrue(r.renderable)
        assertEquals(CanonicalPlacement.IDENTITY, r.canonical)
    }

    @Test
    fun cutover_matrixEqualsHistoricalRenderer() {
        // Over a grid of placements (present canonical) and models: the production render matrix for a
        // canonical-stored entity equals the historical renderer matrix (ResolvedModelTransform, itself
        // pinned to android.opengl.Matrix by ModelTransformGoldenTest). Canonical-only storage lands every
        // point identically. The tolerance is the independent float-vs-double bound CanonicalPlacementTest
        // uses against the same oracle (the removed fromLegacy shared the Double pipeline, hence its tighter
        // bound; the golden oracle is Float, so the honest end-to-end bound is 1e-3).
        val samples = listOf(
            ModelPlacement(scale = 2.5f, yawDeg = 37.25f, pitchDeg = -12.5f, rollDeg = 4.75f,
                verticalOffsetM = -0.35f, originOffsetXM = 1.25f, originOffsetYM = -0.5f, originOffsetZM = 3f,
                moveEastM = 0.8f, moveNorthM = -2.2f, moveUpM = 0.15f),
            ModelPlacement(scale = 0.001f, yawDeg = -127.9f, originOffsetXM = -150f, moveNorthM = 12f),
            ModelPlacement(yawDeg = 90f, pitchDeg = 90f),
            ModelPlacement(),
        )
        var compared = 0
        for (b in bounds) for (s in samples) {
            val mhe = maxOf(b.size.x, b.size.y, b.size.z) / 2f
            val entity = coord(
                modelVerticalOffsetM = s.verticalOffsetM.toDouble(),
                originX = s.originOffsetXM.toDouble(), originY = s.originOffsetYM.toDouble(), originZ = s.originOffsetZM.toDouble(),
            ).withCanonical(CanonicalPlacement.fromResolved(s))
            val expected = ResolvedModelTransform(
                b, ModelPlacement.resolve(entity, model()), 1.5f, mhe).correctionMatrix()
            val canonical = ResolvedPlacement.resolve(entity, model()).correctionMatrix(b, 1.5f, mhe)!!
            assertMatrixEquals(expected, canonical, "cutover $s")
            compared++
        }
        assertTrue(compared >= 12)
    }

    @Test
    fun absentCanonical_inheritsModelDefault_andRenders() {
        // A model-linked coordinate with no canonical columns renders from the model default (frozen as
        // canonical), matrix-identical to the legacy resolution of the same model default.
        val entity = coord()
        val r = ResolvedPlacement.resolve(entity, model(defaultScale = 2.0, defaultYawDeg = 45.0))
        assertTrue(r.renderable)
        val b = bounds[1]; val mhe = maxOf(b.size.x, b.size.y, b.size.z) / 2f
        val expected = ResolvedModelTransform(
            b, ModelPlacement.resolve(entity, model(defaultScale = 2.0, defaultYawDeg = 45.0)), 1f, mhe).correctionMatrix()
        assertMatrixEquals(expected, r.correctionMatrix(b, 1f, mhe)!!, "absent→default")
    }

    @Test
    fun incompleteCanonical_isNotRenderable_withReason() {
        // Seven of eight columns set (a torn write) → not renderable, surfaced, no invented placement (§9).
        val entity = coord().withCanonical(CanonicalPlacement.IDENTITY).copy(modelAdjEusZM = null)
        val r = ResolvedPlacement.resolve(entity, model())
        assertFalse(r.renderable)
        assertNull(r.canonical)
        assertTrue(r.statusReason!!.contains("incomplete"))
    }

    @Test
    fun invalidCanonical_isNotRenderable_withReason() {
        // All columns set but a zero-norm quaternion → not renderable, surfaced (§9).
        val entity = coord().copy(
            modelQuatW = 0.0, modelQuatX = 0.0, modelQuatY = 0.0, modelQuatZ = 0.0,
            modelAdjScale = 1.0, modelAdjEusXM = 0.0, modelAdjEusYM = 0.0, modelAdjEusZM = 0.0)
        val r = ResolvedPlacement.resolve(entity, model())
        assertFalse(r.renderable)
        assertNull(r.canonical)
        assertTrue(r.statusReason!!.contains("invalid"))
    }

    @Test
    fun withMove_composesOntoCanonical_matchingApplyMove() {
        val r = ResolvedPlacement.resolve(
            coord().withCanonical(CanonicalPlacement.fromResolved(ModelPlacement(yawDeg = 20f))), model())
        val move = ModelMove(eastM = 1.1f, northM = -0.4f, upM = 0.25f, yawDeg = 15f)
        assertEquals(r.canonical!!.applyMove(move), r.withMove(move).canonical)
        // A non-renderable placement is unchanged by a move.
        val bad = ResolvedPlacement(null, r.placementOrigin, r.originOffset, r.verticalOffsetM, "x")
        assertFalse(bad.withMove(move).renderable)
    }
}
