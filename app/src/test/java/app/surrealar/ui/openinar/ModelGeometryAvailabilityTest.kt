package app.surrealar.ui.openinar

import org.junit.Assert.assertEquals
import org.junit.Test

class ModelGeometryAvailabilityTest {
    @Test fun preflightDistinguishesFormatSizeAndTestAssets() {
        val limit = ModelGeometryAvailability.MAX_FILE_BYTES
        assertEquals(ModelGeometryAvailability.READY,
            ModelGeometryAvailability.preflight(false, "survey.GLB", limit))
        assertEquals(ModelGeometryAvailability.FILE_LIMIT,
            ModelGeometryAvailability.preflight(false, "survey.glb", limit + 1))
        assertEquals(ModelGeometryAvailability.UNSUPPORTED_FORMAT,
            ModelGeometryAvailability.preflight(false, "survey.gltf", 1024))
        assertEquals(ModelGeometryAvailability.TEST_ASSET,
            ModelGeometryAvailability.preflight(true, "cube.glb", 1024))
    }

    @Test fun extractionDistinguishesBudgetFromOtherFailures() {
        assertEquals(ModelGeometryAvailability.MESH_LIMIT,
            ModelGeometryAvailability.extractionFailure(IllegalArgumentException("Mesh extraction budget exceeded")))
        assertEquals(ModelGeometryAvailability.UNSUPPORTED_GEOMETRY,
            ModelGeometryAvailability.extractionFailure(IllegalArgumentException("Invalid GLB container")))
    }
}
