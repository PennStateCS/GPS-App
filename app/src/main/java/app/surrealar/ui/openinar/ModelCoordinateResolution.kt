package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.ar.calibration.ModelSurveyTransform
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint

/** App revision and survey provenance around GeoKit's immutable numerical transform. */
internal class ModelCoordinateResolution(
    val modelRevision: String,
    val surveyFrame: String,
    correctionMatrix: FloatArray,
    anchor: LocalEnu,
    survey: LocalEnu,
    /** Model-local axis-aligned bounds of the picking mesh (the frame of paired model points), if known. */
    private val localBounds: io.github.pennstatecs.geokit.models.mesh.MeshBox? = null,
) {
    init { require(modelRevision.isNotBlank() && surveyFrame.isNotBlank()) }
    private val transform = ModelSurveyTransform(correctionMatrix,anchor,survey)

    fun resolve(local: MeshPoint): CalibrationPoint = transform.resolve(local.x,local.y,local.z)

    /** The eight local bounding-box corners resolved into the survey frame: a conservative model footprint for
     * geometry diagnostics (it over-states the extent of a model that does not fill its box). Empty if unknown. */
    fun footprint(): List<CalibrationPoint> {
        val b = localBounds ?: return emptyList()
        return (0 until 8).map { i ->
            resolve(MeshPoint(if (i and 1 == 0) b.min.x else b.max.x,
                if (i and 2 == 0) b.min.y else b.max.y, if (i and 4 == 0) b.min.z else b.max.z))
        }
    }

    fun controls(manager: ControlPointCorrespondenceManager,
        role: ControlPointCorrespondenceManager.Role): List<ControlPoint> =
        manager.controls(role, modelRevision, surveyFrame, ::resolve)
}
