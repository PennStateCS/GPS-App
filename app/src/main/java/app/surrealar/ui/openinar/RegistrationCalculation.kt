package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*

/** Read-only registration in the anchor's ENU frame; never edits model placement. */
internal object RegistrationCalculation {
    // Engineering policy, not a survey accuracy standard. Both source and target
    // weighted horizontal RMS radii must exceed this floor.
    const val MIN_HEADING_RADIUS_M = 0.10

    data class Result(
        val fitCount: Int,
        val checkCount: Int,
        val sourceGeometry: ControlGeometry?,
        val targetGeometry: ControlGeometry?,
        val minimumHeadingRadiusM: Double,
        val translation: CalibrationFit?,
        val heading: CalibrationFit?,
        val headingUnavailable: String?
    )

    fun calculate(manager: ControlPointCorrespondenceManager, resolution: ModelCoordinateResolution,
        minimumHeadingRadiusM: Double = MIN_HEADING_RADIUS_M): Result {
        require(minimumHeadingRadiusM.isFinite() && minimumHeadingRadiusM > 0)
        val fit = resolution.controls(manager, ControlPointCorrespondenceManager.Role.FIT)
        val check = resolution.controls(manager, ControlPointCorrespondenceManager.Role.CHECK)
        if (fit.isEmpty()) return Result(0,check.size,null,null,minimumHeadingRadiusM,null,null,"No fit controls")
        val source = CalibrationDiagnostics.geometry(fit)
        val target = CalibrationDiagnostics.geometry(fit.map { ControlPoint(it.id,it.target,it.source,it.weight) })
        val translation = ControlPointCalibration.fitTranslation(fit)
        val heading = try {
            ControlPointCalibration.fitHeading(fit,minimumHeadingRadiusM)
        } catch (e: InsufficientControlGeometryException) {
            return Result(fit.size,check.size,source,target,minimumHeadingRadiusM,translation,null,
                e.message ?: "Insufficient heading geometry")
        }
        return Result(fit.size,check.size,source,target,minimumHeadingRadiusM,translation,heading,null)
    }
}
