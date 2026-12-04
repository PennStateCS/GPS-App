package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*

/** Read-only registration in the anchor's ENU frame; never edits model placement. */
internal object RegistrationCalculation {
    // Engineering policy, not a survey accuracy standard. Both source and target
    // weighted horizontal RMS radii must exceed this floor.
    const val MIN_HEADING_RADIUS_M = 0.10

    /**
     * Immutable, thread-confinement-free snapshot of everything [calculate] reads.
     *
     * [ControlPointCorrespondenceManager] is mutable session state owned by the main thread, and
     * [ModelCoordinateResolution] resolves against the renderer's cached placement, so neither may
     * be handed to a background computation. Resolve on the main thread into this, then compute
     * anywhere. The lists are copied and unmodifiable; `ControlPoint` and `CalibrationPoint` are
     * themselves immutable.
     */
    class Inputs internal constructor(fit: List<ControlPoint>, check: List<ControlPoint>,
        footprint: List<CalibrationPoint> = emptyList()) {
        val fit: List<ControlPoint> = java.util.Collections.unmodifiableList(ArrayList(fit))
        val check: List<ControlPoint> = java.util.Collections.unmodifiableList(ArrayList(check))
        /** Model footprint in the same frame as the control sources; geometry diagnostics only. */
        val footprint: List<CalibrationPoint> = java.util.Collections.unmodifiableList(ArrayList(footprint))
    }

    /** Resolves the controls for [calculate]. Must run on the thread that owns [manager]. */
    fun snapshot(manager: ControlPointCorrespondenceManager,
        resolution: ModelCoordinateResolution): Inputs {
        require(manager.modelRevision == resolution.modelRevision && manager.surveyFrame == resolution.surveyFrame)
        manager.requireDistinctResolved(resolution::resolve)
        return Inputs(
            resolution.controls(manager, ControlPointCorrespondenceManager.Role.FIT),
            resolution.controls(manager, ControlPointCorrespondenceManager.Role.CHECK),
            resolution.footprint())
    }

    /** Resolves and computes in one step; only safe on the thread that owns [manager]. */
    fun calculate(manager: ControlPointCorrespondenceManager, resolution: ModelCoordinateResolution,
        minimumHeadingRadiusM: Double = MIN_HEADING_RADIUS_M,
        criteria: RegistrationQuality.Criteria = RegistrationQuality.Criteria()): RegistrationAssessment.Result =
        calculate(snapshot(manager, resolution), minimumHeadingRadiusM, criteria)

    /**
     * Pure: reads only [inputs]. Safe on any thread, and safe to discard when its inputs go stale.
     * The caller must revalidate the live session against the snapshot before publishing a result.
     */
    fun calculate(inputs: Inputs,
        minimumHeadingRadiusM: Double = MIN_HEADING_RADIUS_M,
        criteria: RegistrationQuality.Criteria = RegistrationQuality.Criteria()): RegistrationAssessment.Result {
        return RegistrationAssessment.calculate(inputs.fit,inputs.check,minimumHeadingRadiusM,criteria,
            footprint=inputs.footprint)
    }
}
