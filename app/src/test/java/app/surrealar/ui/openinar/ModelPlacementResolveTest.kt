package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPlacementResolveTest {

    private val model = ModelEntity(id = "m", name = "M", fileName = "m.glb", filePath = "/m.glb", fileSize = 1, dateAdded = 0)
    private fun point(scale: Double?) = CoordinateEntity(
        id = "c", name = "C", latitude = 41.0, longitude = -76.0, altitude = 100.0, timestamp = 0, icon = "ic_pin",
        color = 0, modelScale = scale,
    )

    @Test fun `a valid per-point scale is used as stored`() {
        assertEquals(2.5f, ModelPlacement.resolve(point(2.5), model).scale)
        assertEquals(model.defaultScale.toFloat(), ModelPlacement.resolve(point(null), model).scale)
    }

    /** Invalid stored scales render at 1, the same rule model readiness uses (no collapsed or mirrored model). */
    @Test fun `an invalid stored scale renders at 1`() {
        for (bad in listOf(0.0, -2.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals("$bad", 1f, ModelPlacement.resolve(point(bad), model).scale)
        }
    }
}
