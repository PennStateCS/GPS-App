package app.surrealar.ui.models.readiness

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.data.repository.mapper.toDomain
import app.surrealar.domain.model.FileType
import app.surrealar.domain.model.Model
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.modelDefaultCanonical
import app.surrealar.ui.openinar.placement.resolveDisplayPlacement
import app.surrealar.ui.openinar.resolve
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelCorrectionMatrix
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The placement the renderer draws, the readiness preview shows and readiness evaluates come from one
 * resolution and one maths (geokit-ar ModelTransform), saved moves included. DB v19: the per-point
 * adjustment (scale/rotation/move) lives in the canonical columns; anchoring metadata (origin preset,
 * origin/vertical offsets) stays on the retained columns.
 */
class PlacementParityTest {

    private val modelEntity = ModelEntity(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0,
        defaultScale = 1.5, defaultYawDeg = 10.0, originOffsetXM = 0.2, originOffsetYM = 0.0, originOffsetZM = -0.3)
    private val model = Model(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0,
        fileType = FileType.values().first(), defaultScale = 1.5, defaultYawDeg = 10.0, originOffsetXM = 0.2, originOffsetYM = 0.0, originOffsetZM = -0.3)

    /** The model's default pose as a canonical placement (scale 1.5, yaw 10), the base operator moves compose onto. */
    private val defaultCanonical = modelDefaultCanonical(model)

    /** A coordinate: anchoring metadata on the retained columns, the adjustment (if any) in the canonical columns. */
    private fun entity(
        origin: String? = null,
        vo: Double? = null, ox: Double? = null, oy: Double? = null, oz: Double? = null,
        canonical: CanonicalPlacement? = null,
    ): CoordinateEntity {
        val base = CoordinateEntity(
            id = "c", name = "C", latitude = 41.0, longitude = -76.0, altitude = 100.0, timestamp = 0, icon = "ic_pin", color = 0,
            modelPlacementOrigin = origin, modelVerticalOffsetM = vo,
            modelOriginOffsetXM = ox, modelOriginOffsetYM = oy, modelOriginOffsetZM = oz,
        )
        val k = canonical?.toColumns() ?: return base
        return base.copy(
            modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
            modelAdjScale = k.scale, modelAdjEusXM = k.eastUpSouthXM, modelAdjEusYM = k.eastUpSouthYM, modelAdjEusZM = k.eastUpSouthZM,
        )
    }

    /** The model default pose with an operator move folded in — exactly how a saved AR move is stored. */
    private fun moved(e: Float = 0f, n: Float = 0f, u: Float = 0f, yaw: Float = 0f) =
        defaultCanonical.applyMove(ModelMove(eastM = e, northM = n, upM = u, yawDeg = yaw))

    private fun absolute(p: ModelPlacement) = CanonicalPlacement.fromResolved(p)

    /** LinkFacts exactly as the repository builds them: the display resolution of the stored columns. */
    private fun link(e: CoordinateEntity): LinkFacts {
        val p = e.toDomain().resolveDisplayPlacement(model)
        return LinkFacts(
            coordinateId = e.id, coordinateName = e.name, placementOrigin = e.modelPlacementOrigin,
            scale = p.scale.toDouble(), yawDeg = p.yawDeg.toDouble(), pitchDeg = p.pitchDeg.toDouble(), rollDeg = p.rollDeg.toDouble(),
            verticalOffsetM = p.verticalOffsetM.toDouble(),
            originOffsetXM = p.originOffsetXM.toDouble(), originOffsetYM = p.originOffsetYM.toDouble(), originOffsetZM = p.originOffsetZM.toDouble(),
            moveUpM = p.moveUpM.toDouble(), moveEastM = p.moveEastM.toDouble(), moveNorthM = p.moveNorthM.toDouble(),
        )
    }

    private val cases = listOf(
        entity(null),
        entity("ORIGIN"), entity("CENTER"), entity("BOTTOM_CENTER"),
        entity("CUSTOM", ox = 0.4, oy = -0.1, oz = 0.25),
        entity("BOTTOM_CENTER", canonical = moved(e = 1.2f)),                        // horizontal move east
        entity("BOTTOM_CENTER", canonical = moved(n = -0.7f)),                       // horizontal move north
        entity("BOTTOM_CENTER", canonical = moved(u = 0.35f)),                       // vertical move
        entity("CUSTOM", ox = 0.1, vo = 0.15, canonical = absolute(ModelPlacement(
            scale = 2.0f, yawDeg = 47.0f, pitchDeg = -90.0f, rollDeg = 12.0f,
            moveEastM = 0.5f, moveNorthM = 0.8f, moveUpM = -0.2f))),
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
        val moved = ArPlacementPreview(bounds, ArPlacementPreview.placementFor(link(entity("BOTTOM_CENTER", canonical = moved(e = 1.0f))), model))
        // A world point 1 m east of the surveyed point in the moved placement is the surveyed point of the unmoved one.
        val a = moved.toLocal(Vec3(1f, 0f, 0f)); val b = still.toLocal(Vec3(0f, 0f, 0f))
        assertEquals(b.x, a.x, 1e-5f); assertEquals(b.y, a.y, 1e-5f); assertEquals(b.z, a.z, 1e-5f)
    }

    @Test fun `an invalid canonical adjustment falls back to the model default, identically everywhere`() {
        // Every canonical column set but not a usable similarity (non-finite translation): both the renderer
        // entity path and the preview LinkFacts path fall back to the model default pose; invalid anchoring
        // offsets are sanitised to finite values.
        val bad = entity("CENTER", vo = Double.NaN, ox = Double.NaN).copy(
            modelQuatW = 1.0, modelQuatX = 0.0, modelQuatY = 0.0, modelQuatZ = 0.0,
            modelAdjScale = 1.0, modelAdjEusXM = Double.NaN, modelAdjEusYM = 0.0, modelAdjEusZM = 0.0)
        val p = ModelPlacement.resolve(bad, modelEntity)
        assertEquals(p, ArPlacementPreview.placementFor(link(bad), model))
        assertEquals("invalid canonical → model default scale", 1.5f, p.scale)
        assertEquals("invalid canonical → model default yaw", 10f, p.yawDeg)
        for (v in listOf(p.pitchDeg, p.rollDeg, p.verticalOffsetM, p.originOffsetXM, p.moveEastM, p.moveNorthM, p.moveUpM)) assertTrue(v.isFinite())
    }

    @Test fun `no link uses the model defaults`() {
        val p = ArPlacementPreview.placementFor(null, model)
        assertEquals(1.5f, p.scale); assertEquals(10f, p.yawDeg); assertEquals(ModelPlacementOrigin.CENTER, p.placementOrigin)
    }
}
