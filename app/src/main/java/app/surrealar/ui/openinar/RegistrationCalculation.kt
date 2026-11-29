package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*

/** Read-only registration in the anchor's ENU frame; never edits model placement. */
internal object RegistrationCalculation {
    // Engineering policy, not a survey accuracy standard. Both source and target
    // weighted horizontal RMS radii must exceed this floor.
    const val MIN_HEADING_RADIUS_M = 0.10

    data class Assessment(val fitBefore: ResidualReport?, val checkBefore: ResidualReport?,
        val translationCheck: ResidualReport?, val headingCheck: ResidualReport?,
        val warnings: List<String>)

    /**
     * Immutable, thread-confinement-free snapshot of everything [calculate] reads.
     *
     * [ControlPointCorrespondenceManager] is mutable session state owned by the main thread, and
     * [ModelCoordinateResolution] resolves against the renderer's cached placement, so neither may
     * be handed to a background computation. Resolve on the main thread into this, then compute
     * anywhere. The lists are copied and unmodifiable; `ControlPoint` and `CalibrationPoint` are
     * themselves immutable.
     */
    class Inputs internal constructor(fit: List<ControlPoint>, check: List<ControlPoint>) {
        val fit: List<ControlPoint> = java.util.Collections.unmodifiableList(ArrayList(fit))
        val check: List<ControlPoint> = java.util.Collections.unmodifiableList(ArrayList(check))
    }

    /** Resolves the controls for [calculate]. Must run on the thread that owns [manager]. */
    fun snapshot(manager: ControlPointCorrespondenceManager,
        resolution: ModelCoordinateResolution): Inputs {
        require(manager.modelRevision == resolution.modelRevision && manager.surveyFrame == resolution.surveyFrame)
        manager.requireDistinctResolved(resolution::resolve)
        return Inputs(
            resolution.controls(manager, ControlPointCorrespondenceManager.Role.FIT),
            resolution.controls(manager, ControlPointCorrespondenceManager.Role.CHECK))
    }

    data class Result(
        val fitCount: Int,
        val checkCount: Int,
        val sourceGeometry: ControlGeometry?,
        val targetGeometry: ControlGeometry?,
        val minimumHeadingRadiusM: Double,
        val translation: CalibrationFit?,
        val heading: CalibrationFit?,
        val headingUnavailable: String?,
        val assessment: Assessment,
        val quality: RegistrationQuality.Result
    )

    /** Resolves and computes in one step; only safe on the thread that owns [manager]. */
    fun calculate(manager: ControlPointCorrespondenceManager, resolution: ModelCoordinateResolution,
        minimumHeadingRadiusM: Double = MIN_HEADING_RADIUS_M,
        criteria: RegistrationQuality.Criteria = RegistrationQuality.Criteria()): Result =
        calculate(snapshot(manager, resolution), minimumHeadingRadiusM, criteria)

    /**
     * Pure: reads only [inputs]. Safe on any thread, and safe to discard when its inputs go stale.
     * The caller must revalidate the live session against the snapshot before publishing a result.
     */
    fun calculate(inputs: Inputs,
        minimumHeadingRadiusM: Double = MIN_HEADING_RADIUS_M,
        criteria: RegistrationQuality.Criteria = RegistrationQuality.Criteria()): Result {
        require(minimumHeadingRadiusM.isFinite() && minimumHeadingRadiusM > 0)
        val fit = inputs.fit
        val check = inputs.check
        val identity = HeadingTransform(0.0,CalibrationPoint(0.0,0.0,0.0))
        fun evaluate(t: HeadingTransform, points: List<ControlPoint>): ResidualReport? =
            if (points.isEmpty()) null else ControlPointCalibration.evaluate(t,points)
        val beforeFit = evaluate(identity,fit)
        val beforeCheck = evaluate(identity,check)
        if (fit.isEmpty()) return Result(0,check.size,null,null,minimumHeadingRadiusM,null,null,"No fit controls",
            Assessment(beforeFit,beforeCheck,null,null,listOf("No fit controls")),
            RegistrationQuality.calculate(fit,check,null,null,minimumHeadingRadiusM,criteria))

        val source = CalibrationDiagnostics.geometry(fit)
        val target = CalibrationDiagnostics.geometry(fit.map { ControlPoint(it.id,it.target,it.source,it.weight) })
        val translation = ControlPointCalibration.fitTranslation(fit)
        var headingIssue: String? = null
        val heading = try {
            ControlPointCalibration.fitHeading(fit,minimumHeadingRadiusM)
        } catch (e: InsufficientControlGeometryException) {
            headingIssue = e.message ?: "Insufficient heading geometry"
            null
        }
        val translationCheck = evaluate(translation.transform,check)
        val headingCheck = heading?.let { evaluate(it.transform,check) }
        val warnings = buildList {
            if (fit.size < 3) add("Few fit controls; limited redundancy")
            if (check.isEmpty()) add("No independent check points")
            else if (check.size == 1) add("Only one independent check point")
            if (source.spreadRatio?.let { it < .1 } == true ||
                target.spreadRatio?.let { it < .1 } == true) add("Controls are nearly collinear; limited spatial coverage")
            if (minOf(source.rmsRadiusM,target.rmsRadiusM) < minimumHeadingRadiusM*3)
                add("Short control spread; heading may be sensitive to observation errors")
            if (beforeCheck != null && translationCheck != null &&
                translationCheck.spatialRmsM > beforeCheck.spatialRmsM + 1e-9)
                add("Translation worsens check-point RMS")
            if (beforeCheck != null && headingCheck != null &&
                headingCheck.spatialRmsM > beforeCheck.spatialRmsM + 1e-9)
                add("Heading worsens check-point RMS")
            if (translationCheck != null && headingCheck != null &&
                headingCheck.spatialRmsM > translationCheck.spatialRmsM + 1e-9)
                add("Heading has worse check-point RMS than translation alone")
        }
        return Result(fit.size,check.size,source,target,minimumHeadingRadiusM,translation,heading,headingIssue,
            Assessment(beforeFit,beforeCheck,translationCheck,headingCheck,warnings),
            RegistrationQuality.calculate(fit,check,translation,heading,minimumHeadingRadiusM,criteria))
    }
}
