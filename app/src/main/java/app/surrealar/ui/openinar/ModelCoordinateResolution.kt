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
    survey: LocalEnu
) {
    init { require(modelRevision.isNotBlank() && surveyFrame.isNotBlank()) }
    private val transform = ModelSurveyTransform(correctionMatrix,anchor,survey)

    fun resolve(local: MeshPoint): CalibrationPoint = transform.resolve(local.x,local.y,local.z)

    fun controls(manager: ControlPointCorrespondenceManager,
        role: ControlPointCorrespondenceManager.Role): List<ControlPoint> =
        manager.controls(role, modelRevision, surveyFrame, ::resolve)
}
