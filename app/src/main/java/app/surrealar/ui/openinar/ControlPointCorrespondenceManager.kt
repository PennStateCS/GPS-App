package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.models.mesh.MeshPoint

/**
 * Session-local control pairs for ONE model revision and ONE surveyed ENU frame.
 * The caller must establish frame identity (origin, datum, epoch and height reference)
 * and resolve authored model coordinates into that frame before fitting.
 * AR tracking/world coordinates are deliberately not stored or used as survey targets.
 */
internal class ControlPointCorrespondenceManager(
    val modelRevision: String,
    val surveyFrame: String
) {
    init { require(modelRevision.isNotBlank() && surveyFrame.isNotBlank()) }

    enum class Role { FIT, CHECK }

    data class Pairing(
        val referenceId: String,
        val local: MeshPoint,
        val target: CalibrationPoint,
        val role: Role,
        val weight: Double,
        val snap: ModelCorrespondenceGeometry.Snap,
        val triangleIndex: Int,
        val snapDisplacementM: Double
    )

    private val pairs = linkedMapOf<String, Pairing>()

    fun snapshot(): List<Pairing> = pairs.values.toList()

    /** Explicit replacement is required so an accidental repeated selection cannot overwrite a control. */
    fun add(referenceId: String, selection: ModelCorrespondenceGeometry.Selection,
        target: CalibrationPoint, targetFrame: String, role: Role = Role.FIT,
        weight: Double = 1.0, replace: Boolean = false) {
        require(targetFrame == surveyFrame) { "Survey frame mismatch" }
        require(referenceId.isNotBlank() && weight.isFinite() && weight > 0.0)
        require(listOf(selection.local.x, selection.local.y, selection.local.z).all { it.isFinite() })
        require(selection.triangleIndex >= 0 && selection.snapDisplacementM.isFinite() &&
            selection.snapDisplacementM >= 0.0)
        require(replace || referenceId !in pairs) { "Reference already paired" }
        require(pairs.values.none {
            it.referenceId != referenceId && it.local.x == selection.local.x &&
                it.local.y == selection.local.y && it.local.z == selection.local.z
        }) { "Model location already paired" }
        pairs[referenceId] = Pairing(referenceId, selection.local, target, role, weight,
            selection.snap, selection.triangleIndex, selection.snapDisplacementM)
    }

    fun changeRole(referenceId: String, role: Role): Boolean {
        val pair = pairs[referenceId] ?: return false
        pairs[referenceId] = pair.copy(role = role)
        return true
    }

    fun remove(referenceId: String): Boolean = pairs.remove(referenceId) != null
    fun clear() = pairs.clear()

    /**
     * Resolve each source afresh using a single placement snapshot supplied by the caller.
     * No implicit axis swap, unit conversion, datum conversion or renderer-world substitution.
     * Check points are exported separately and must never be included in a fit.
     */
    fun controls(role: Role, currentModelRevision: String, frame: String,
        resolveSource: (MeshPoint) -> CalibrationPoint): List<ControlPoint> {
        require(currentModelRevision == modelRevision) { "Model revision changed" }
        require(frame == surveyFrame) { "Survey frame mismatch" }
        return snapshot().filter { it.role == role }.map {
            ControlPoint(it.referenceId, resolveSource(it.local), it.target, it.weight)
        }
    }
}
