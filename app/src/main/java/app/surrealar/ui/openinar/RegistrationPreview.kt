package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import kotlin.math.hypot

/** Immutable registration proposal. A visual preview must never mutate session moves or undo history. */
internal class RegistrationPreview(
    val original: ModelMove,
    val candidate: ModelMove,
    val originalPlacement: ModelPlacement,
    val candidatePlacement: ModelPlacement,
    val scale: Float,
    val pairs: List<ControlPointCorrespondenceManager.Pairing>,
    private val predictedFit: ResidualReport,
    private val predictedCheck: ResidualReport?
) {
    data class Verification(val maximumDifferenceM: Double, val count: Int) {
        val matches: Boolean get() = count > 0 && maximumDifferenceM <= TOLERANCE_M
    }

    fun isCurrent(move: ModelMove, placement: ModelPlacement, currentScale: Float,
        manager: ControlPointCorrespondenceManager): Boolean =
        move == original && placement == originalPlacement && currentScale == scale &&
            manager.snapshot() == pairs

    /** Compare predicted and actual renderer-derived signed residual vectors, not just RMS.
     * This is numerical consistency, NOT a measurement of physical AR accuracy. */
    fun verify(manager: ControlPointCorrespondenceManager, resolution: ModelCoordinateResolution): Verification {
        require(manager.snapshot() == pairs) { "Controls changed" }
        val identity = HeadingTransform(0.0,CalibrationPoint(0.0,0.0,0.0))
        var max = 0.0
        var count = 0
        for ((role, predicted) in listOf(ControlPointCorrespondenceManager.Role.FIT to predictedFit,
            ControlPointCorrespondenceManager.Role.CHECK to predictedCheck)) {
            val controls = resolution.controls(manager,role)
            require(controls.size == (predicted?.residuals?.size ?: 0)) { "Residual count changed" }
            if (controls.isEmpty()) continue
            val actual = ControlPointCalibration.evaluate(identity,controls)
            val expected = requireNotNull(predicted).residuals.associateBy { it.id }
            for (r in actual.residuals) {
                val p = requireNotNull(expected[r.id]).delta
                val d = r.delta
                max = maxOf(max,hypot(hypot(d.eastM-p.eastM,d.northM-p.northM),d.upM-p.upM))
                count++
            }
        }
        return Verification(max,count)
    }

    companion object {
        // Renderer Float rounding allowance, not a survey acceptance tolerance.
        const val TOLERANCE_M = 0.001
    }
}
