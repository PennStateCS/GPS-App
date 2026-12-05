package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPlacementResolveTest {

    private val model = ModelEntity(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0)

    /** A point with [canonicalScale] baked into an identity-rotation canonical record, or none at all. */
    private fun point(canonicalScale: Double?): CoordinateEntity {
        val base = CoordinateEntity(
            id = "c", name = "C", latitude = 41.0, longitude = -76.0, altitude = 100.0, timestamp = 0, icon = "ic_pin",
            color = 0,
        )
        return if (canonicalScale == null) base else base.copy(
            modelQuatW = 1.0, modelQuatX = 0.0, modelQuatY = 0.0, modelQuatZ = 0.0,
            modelAdjScale = canonicalScale, modelAdjEusXM = 0.0, modelAdjEusYM = 0.0, modelAdjEusZM = 0.0,
        )
    }

    @Test fun `a valid per-point canonical scale is used as stored`() {
        assertEquals(2.5f, ModelPlacement.resolve(point(2.5), model).scale)
        assertEquals(model.defaultScale.toFloat(), ModelPlacement.resolve(point(null), model).scale)
    }

    /**
     * An invalid stored scale makes the canonical record [CanonicalPlacement.ColumnState.Invalid], so the
     * display resolver falls back to the model default rather than drawing a collapsed or mirrored model.
     */
    @Test fun `an invalid stored canonical scale falls back to the model default`() {
        for (bad in listOf(0.0, -2.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals("$bad", model.defaultScale.toFloat(), ModelPlacement.resolve(point(bad), model).scale)
        }
    }
}
