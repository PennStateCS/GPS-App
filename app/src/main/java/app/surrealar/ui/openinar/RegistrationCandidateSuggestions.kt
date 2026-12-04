package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.Reason
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.SuggestedRole
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import java.util.Locale
import kotlin.math.hypot

/**
 * Advisory list of existing survey points that would strengthen the control geometry. Never pairs a point: the operator
 * must still find the matching model feature, and the pair is then validated as usual.
 *
 * A candidate's approximate model-frame position is its anchor-ENU coordinate, mapped back through the calculated
 * heading correction when one is supplied (otherwise the current placement is assumed roughly right). Candidates must
 * pass the same provenance checks as a pairing ([SurveyReferenceController.issue]) and lie within
 * [MAX_DISTANCE_M] of the anchor; the nearest [MAX_CANDIDATES] are ranked.
 */
internal object RegistrationCandidateSuggestions {
    /** App policy: registration is anchor-relative; distant points are not useful candidates. */
    const val MAX_DISTANCE_M = 1000.0
    const val MAX_CANDIDATES = 200
    const val MAX_LISTED = 10

    fun rank(fit: List<ControlPoint>, check: List<ControlPoint>, references: List<CoordinateEntity>,
        issue: (CoordinateEntity) -> String?, toEnu: (CoordinateEntity) -> CalibrationPoint,
        correction: HeadingTransform?, footprint: List<CalibrationPoint> = emptyList()): List<ControlCandidateAssistance.Suggestion> {
        val used = (fit + check).map { it.id }.toSet()
        val candidates = references.asSequence()
            .filter { it.id !in used && issue(it) == null }
            .map { it.id to toEnu(it) }
            .filter { (_, p) -> hypot(p.eastM, p.northM) <= MAX_DISTANCE_M }
            .sortedBy { (_, p) -> hypot(hypot(p.eastM, p.northM), p.upM) }
            .distinctBy { it.first }
            .take(MAX_CANDIDATES)
            .map { (id, target) -> ControlCandidateAssistance.Candidate(id, correction?.inverse(target) ?: target) }
            .toList()
        return ControlCandidateAssistance.rank(ControlGeometryAssessment.Model.HEADING, fit, check, candidates, footprint)
    }

    private fun reason(r: Reason) = when (r) {
        Reason.MAKES_SOLVABLE -> "makes translation + heading solvable"
        Reason.REMOVES_CRITICAL_CONTROL -> "makes errors at an existing control detectable"
        Reason.IMPROVES_CONDITIONING -> "improves conditioning"
        Reason.RAISES_LOWEST_REDUNDANCY -> "raises the weakest local redundancy"
        Reason.REDUCES_FOOTPRINT_AMPLIFICATION -> "reduces extrapolation over the model"
        Reason.INDEPENDENT_CHECK -> "independent evidence away from existing controls"
        Reason.REDUNDANT_NEAR_EXISTING -> "next to an existing control; adds little"
    }

    fun format(suggestions: List<ControlCandidateAssistance.Suggestion>, names: Map<String, String>): String = buildString {
        appendLine("Advisory only. Proximity is not a correspondence: pair a point only after identifying the same feature on the model.")
        val useful = suggestions.filter { it.role != SuggestedRole.NONE }
        if (useful.isEmpty()) {
            appendLine(); append("No eligible survey point would add geometry. Survey new controls where the model needs them.")
            return@buildString
        }
        for ((role, title) in listOf(SuggestedRole.FIT to "Would strengthen the fit", SuggestedRole.CHECK to "Useful as independent checks")) {
            val rows = useful.filter { it.role == role }.take(MAX_LISTED)
            if (rows.isEmpty()) continue
            appendLine(); appendLine(title)
            for (s in rows) {
                val distance = if (s.nearestExistingM.isFinite())
                    String.format(Locale.US, " (%.1f m from nearest control)", s.nearestExistingM) else ""
                appendLine("• ${names[s.id] ?: s.id} — ${s.reasons.joinToString("; ") { reason(it) }}$distance")
            }
        }
        val skipped = suggestions.count { it.role == SuggestedRole.NONE }
        if (skipped > 0) { appendLine(); append("$skipped nearby point(s) omitted: next to existing controls.") }
    }
}
