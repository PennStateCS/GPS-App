package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlPointCalibration
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class ControlPointCorrespondenceManagerTest {
    private val manager = ControlPointCorrespondenceManager("model-v1", "site-enu")
    private fun selection(x: Double) = ModelCorrespondenceGeometry.Selection(
        MeshPoint(x, 0.0, 0.0), MeshPoint(999.0, 999.0, 999.0), 0,
        1.0, 0.0, ModelCorrespondenceGeometry.Snap.VERTEX)
    private fun target(x: Double) = CalibrationPoint(x, 2.0, 3.0)
    private fun reject(action: () -> Unit) {
        try { action(); fail("Expected invalid input") } catch (_: IllegalArgumentException) {}
    }

    @Test fun separatesFitAndCheckAndResolvesLocalCoordinates() {
        manager.add("A", selection(0.0), target(10.0), "site-enu")
        manager.add("B", selection(2.0), target(12.0), "site-enu",
            ControlPointCorrespondenceManager.Role.CHECK)
        fun controls(role: ControlPointCorrespondenceManager.Role) =
            manager.controls(role, "model-v1", "site-enu") { CalibrationPoint(it.x, it.y, it.z) }
        val fit = ControlPointCalibration.fitTranslation(controls(ControlPointCorrespondenceManager.Role.FIT))
        assertEquals(10.0, fit.transform.translation.eastM, 1e-9)
        assertEquals(0.0, ControlPointCalibration.evaluate(fit.transform,
            controls(ControlPointCorrespondenceManager.Role.CHECK)).spatialRmsM, 1e-9)
    }

    @Test fun rejectsDuplicateAndFrameMismatchWithoutChangingState() {
        manager.add("A", selection(0.0), target(10.0), "site-enu")
        reject { manager.add("A", selection(1.0), target(11.0), "site-enu") }
        reject { manager.add("B", selection(0.0), target(11.0), "site-enu") }
        reject { manager.add("B", selection(1.0), target(11.0), "other") }
        reject { manager.add("B", selection(1.0), target(11.0), "site-enu", weight = Double.NaN) }
        assertEquals(1, manager.snapshot().size)
    }

    @Test fun requiresCurrentRevisionAndSupportsExplicitReplacementAndRemoval() {
        manager.add("A", selection(0.0), target(10.0), "site-enu")
        reject { manager.controls(ControlPointCorrespondenceManager.Role.FIT, "model-v2", "site-enu") {
            CalibrationPoint(it.x, it.y, it.z)
        } }
        manager.add("A", selection(1.0), target(11.0), "site-enu", replace = true)
        assertEquals(1.0, manager.snapshot().single().local.x, 0.0)
        assertTrue(manager.remove("A"))
        assertFalse(manager.remove("A"))
        manager.add("B", selection(2.0), target(12.0), "site-enu")
        manager.clear()
        assertTrue(manager.snapshot().isEmpty())
    }
}
