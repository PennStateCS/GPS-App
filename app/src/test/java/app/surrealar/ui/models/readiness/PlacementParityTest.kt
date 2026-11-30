package app.surrealar.ui.models.readiness

import io.github.pennstatecs.geokit.ar.model.PlacementResolution

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.domain.model.FileType
import app.surrealar.domain.model.Model
import app.surrealar.ui.openinar.resolve
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelCorrectionMatrix
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The placement the renderer draws, the readiness preview shows and readiness evaluates come from one resolution
 * (PlacementResolution) and one maths (geokit-ar ModelTransform), saved moves included (2026-11-28).
 */
class PlacementParityTest {

    private val modelEntity = ModelEntity(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0,
        defaultScale = 1.5, defaultYawDeg = 10.0, originOffsetXM = 0.2, originOffsetYM = 0.0, originOffsetZM = -0.3)
    private val model = Model(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0,
        fileType = FileType.values().first(), defaultScale = 1.5, defaultYawDeg = 10.0, originOffsetXM = 0.2, originOffsetYM = 0.0, originOffsetZM = -0.3)

    private fun entity(origin: String?, scale: Double? = null, yaw: Double? = null, pitch: Double? = null, roll: Double? = null,
                       vo: Double? = null, ox: Double? = null, oy: Double? = null, oz: Double? = null,
                       me: Double? = null, mn: Double? = null, mu: Double? = null) = CoordinateEntity(
        id = "c", name = "C", latitude = 41.0, longitude = -76.0, altitude = 100.0, timestamp = 0, icon = "ic_pin", color = 0,
        modelPlacementOrigin = origin, modelScale = scale, modelYawDeg = yaw, modelPitchDeg = pitch, modelRollDeg = roll,
        modelVerticalOffsetM = vo, modelOriginOffsetXM = ox, modelOriginOffsetYM = oy, modelOriginOffsetZM = oz,
        modelMoveEastM = me, modelMoveNorthM = mn, modelMoveUpM = mu,
    )

    /** The same stored values as readiness sees them (LinkFacts gets the model's origin defaults from the repository). */
    private fun link(e: CoordinateEntity) = LinkFacts(
        coordinateId = e.id, coordinateName = e.name, placementOrigin = e.modelPlacementOrigin, scale = e.modelScale,
        yawDeg = e.modelYawDeg, pitchDeg = e.modelPitchDeg, rollDeg = e.modelRollDeg, verticalOffsetM = e.modelVerticalOffsetM,
        originOffsetXM = e.modelOriginOffsetXM ?: model.originOffsetXM, originOffsetYM = e.modelOriginOffsetYM ?: model.originOffsetYM,
        originOffsetZM = e.modelOriginOffsetZM ?: model.originOffsetZM,
        moveUpM = e.modelMoveUpM, moveEastM = e.modelMoveEastM, moveNorthM = e.modelMoveNorthM,
    )

    private val cases = listOf(
        entity(null),
        entity("ORIGIN"), entity("CENTER"), entity("BOTTOM_CENTER"),
        entity("CUSTOM", ox = 0.4, oy = -0.1, oz = 0.25),
        entity("BOTTOM_CENTER", me = 1.2),                        // horizontal move east
        entity("BOTTOM_CENTER", mn = -0.7),                       // horizontal move north
        entity("BOTTOM_CENTER", mu = 0.35),                       // vertical move
        entity("CUSTOM", ox = 0.1, me = 0.5, mn = 0.8, mu = -0.2, yaw = 47.0, pitch = -90.0, roll = 12.0, scale = 2.0, vo = 0.15),
    )

    @Test fun `renderer and preview resolve the same placement from the same stored values`() {
        for (e in cases) assertEquals("$e", ModelPlacement.resolve(e, modelEntity), ArPlacementPreview.placementFor(link(e), model))
    }

    /** Forward = the renderer's sequence (ModelCorrectionMatrix.base + ModelTransform.compose with the move nudge). */
    private fun renderedWorld(bounds: ModelBounds, p: ModelPlacement, local: Vec3): FloatArray {
        val offsets = bounds.resolveOffsets(p.placementOrigin, Vec3(p.originOffsetXM, p.originOffsetYM, p.originOffsetZM), p.verticalOffsetM)
        val maxHalf = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f
        val eff = ModelTransform.normalizationScale(maxHalf) * p.scale
        val ap = offsets.anchorPoint
        val n = ModelTransform.nudge(offsets, p)
        val m = ModelTransform.compose(ModelCorrectionMatrix.base(eff, ap.x, ap.y, ap.z), p.yawDeg, p.pitchDeg, p.rollDeg, n.x, n.y, n.z)
        return ModelCorrectionMatrix.transformPoint(m, local.x, local.y, local.z)
    }

    @Test fun `the preview inverts exactly what the renderer draws, saved moves included`() {
        for (bounds in listOf(ModelBounds(Vec3(-2f, 0f, -1f), Vec3(2f, 3f, 1f)),
                              ModelBounds(Vec3(-3000f, 0f, -2500f), Vec3(3000f, 800f, 2500f)))) {   // normalised large model
            for (e in cases) {
                val p = ArPlacementPreview.placementFor(link(e), model)
                val preview = ArPlacementPreview(bounds, p)
                for (local in listOf(bounds.min, bounds.max, Vec3(0.5f, 1f, -0.5f))) {
                    val w = renderedWorld(bounds, p, local)
                    val back = preview.toLocal(Vec3(w[0], w[1], w[2]))
                    val tol = 1e-3f * maxOf(1f, bounds.size.x)
                    assertEquals("$e x", local.x, back.x, tol); assertEquals("$e y", local.y, back.y, tol); assertEquals("$e z", local.z, back.z, tol)
                }
                // The surveyed point (world origin) maps back onto itself through the renderer.
                val sp = preview.surveyedPointLocal
                val w = renderedWorld(bounds, p, sp)
                assertTrue("$e surveyed point", kotlin.math.abs(w[0]) < 1e-2f && kotlin.math.abs(w[1]) < 1e-2f && kotlin.math.abs(w[2]) < 1e-2f)
            }
        }
    }

    @Test fun `a saved move east shifts the preview by exactly the move, once`() {
        val bounds = ModelBounds(Vec3(-1f, 0f, -1f), Vec3(1f, 1f, 1f))
        val still = ArPlacementPreview(bounds, ArPlacementPreview.placementFor(link(entity("BOTTOM_CENTER")), model))
        val moved = ArPlacementPreview(bounds, ArPlacementPreview.placementFor(link(entity("BOTTOM_CENTER", me = 1.0)), model))
        // A world point 1 m east of the surveyed point in the moved placement is the surveyed point of the unmoved one.
        val a = moved.toLocal(Vec3(1f, 0f, 0f)); val b = still.toLocal(Vec3(0f, 0f, 0f))
        assertEquals(b.x, a.x, 1e-5f); assertEquals(b.y, a.y, 1e-5f); assertEquals(b.z, a.z, 1e-5f)
    }

    @Test fun `invalid stored values resolve identically and safely everywhere`() {
        val bad = entity("CENTER", scale = 1e40, yaw = Double.NaN, pitch = Double.POSITIVE_INFINITY, roll = -0.0, vo = Double.NaN,
            ox = Double.NaN, me = Double.NaN, mn = 1e300, mu = Double.NEGATIVE_INFINITY)
        val p = ModelPlacement.resolve(bad, modelEntity)
        assertEquals(p, ArPlacementPreview.placementFor(link(bad), model))
        assertEquals("overflowing scale → 1", 1f, p.scale)
        assertEquals("non-finite yaw → model default", 10f, p.yawDeg)
        for (v in listOf(p.pitchDeg, p.rollDeg, p.verticalOffsetM, p.originOffsetXM, p.moveEastM, p.moveNorthM, p.moveUpM)) assertTrue(v.isFinite())
        // An invalid per-point scale is drawn at 1 (as before), not silently replaced by the model default.
        for (sc in listOf(0.0, -2.0, Double.NaN)) assertEquals("$sc", 1f, ModelPlacement.resolve(entity("CENTER", scale = sc), modelEntity).scale)
    }

    @Test fun `no link uses the model defaults`() {
        val p = ArPlacementPreview.placementFor(null, model)
        assertEquals(1.5f, p.scale); assertEquals(10f, p.yawDeg); assertEquals(ModelPlacementOrigin.CENTER, p.placementOrigin)
    }
}
