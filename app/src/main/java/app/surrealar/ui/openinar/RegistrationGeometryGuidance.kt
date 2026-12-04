package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.FindingType
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.RecommendationType
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Operator wording and archive encoding for GeoKit's [ControlGeometryAssessment]. Advisory only: geometry describes how
 * well the controls can determine a solution, never the accuracy of a placement.
 */
internal object RegistrationGeometryGuidance {
    fun modelLabel(model: ControlGeometryAssessment.Model) = when (model) {
        ControlGeometryAssessment.Model.TRANSLATION -> "Translation only"
        ControlGeometryAssessment.Model.HEADING -> "Translation + heading"
        ControlGeometryAssessment.Model.RIGID -> "Full 3D rigid"
        ControlGeometryAssessment.Model.SIMILARITY -> "3D similarity (with scale)"
    }

    fun classification(c: ControlGeometryAssessment.Classification) = when (c) {
        ControlGeometryAssessment.Classification.UNSOLVABLE -> "cannot be determined from these controls"
        ControlGeometryAssessment.Classification.POORLY_CONDITIONED -> "poorly conditioned"
        ControlGeometryAssessment.Classification.WEAK -> "solvable, geometrically weak"
        ControlGeometryAssessment.Classification.ADEQUATE -> "no geometry findings"
    }

    fun finding(f: ControlGeometryAssessment.Finding): String = finding(f.type, f.ids)

    fun finding(type: FindingType, idList: List<String>): String {
        val ids = if (idList.isEmpty()) "" else " (" + idList.joinToString(", ") + ")"
        return when (type) {
            FindingType.TOO_FEW_CONTROLS -> "Too few fit controls for this model"
            FindingType.UNIDENTIFIABLE -> "Control positions cannot determine this model (coincident, collinear, or no horizontal separation)"
            FindingType.POOR_CONDITIONING -> "Rotation is weakly determined about at least one axis"
            FindingType.NO_REDUNDANCY -> "Exactly determined: residuals cannot reveal control errors"
            FindingType.CRITICAL_CONTROL -> "Errors at these controls are invisible in the residuals; removing one makes the model unsolvable$ids"
            FindingType.WEAKLY_CONTROLLED -> "Most of an error at these controls would be absorbed by the fit$ids"
            FindingType.FOOTPRINT_EXTRAPOLATION -> "Parts of the model are far outside the control network"
            FindingType.FOOTPRINT_OUTSIDE_CONTROL -> "Parts of the model lie outside the area enclosed by fit controls"
            FindingType.ONE_SIDED_DISTRIBUTION -> "Fit controls lie on one side of the model or network"
            FindingType.NO_CHECK_CONTROLS -> "No independent check controls: the solution cannot be validated"
            FindingType.PLANAR_HANDEDNESS_UNRESOLVED -> "Controls are coplanar: a mirrored model cannot be detected"
            FindingType.CLUSTERED_CONTROLS -> "Closely spaced controls add little geometry$ids"
            FindingType.DUPLICATE_COORDINATES -> "Controls share identical model coordinates$ids"
            FindingType.CHECKS_OUTSIDE_FIT_HULL -> "Checks outside the fit area test extrapolation (useful)$ids"
        }
    }

    fun recommendation(r: ControlGeometryAssessment.Recommendation): String = recommendation(r.type, r.ids)

    fun recommendation(type: RecommendationType, idList: List<String>): String {
        val ids = if (idList.isEmpty()) "" else " (" + idList.joinToString(", ") + ")"
        return when (type) {
            RecommendationType.ADD_FIT_CONTROL -> "Add another fit control"
            RecommendationType.ADD_CONTROL_OFF_LINE -> "Add a control well away from the line of existing controls"
            RecommendationType.INCREASE_HORIZONTAL_SEPARATION -> "Increase horizontal separation between controls"
            RecommendationType.ADD_HEIGHT_VARIATION -> "Add a control at a clearly different height"
            RecommendationType.ADD_CHECK_CONTROL -> "Add an independent check control"
            RecommendationType.ADD_CONTROL_AWAY_FROM_CLUSTER -> "Add a control farther from the existing cluster$ids"
            RecommendationType.ADD_REDUNDANT_CONTROL_NEAR -> "Add another control near$ids so an error there becomes detectable"
            RecommendationType.DISTRIBUTE_ACROSS_MODEL -> "Distribute controls across the whole model"
            RecommendationType.AVOID_SINGLE_EDGE -> "Avoid relying on controls along one edge; add controls on the opposite side"
        }
    }

    fun describe(a: ControlGeometryAssessment.Assessment): String = buildString {
        append(modelLabel(a.model)).append(": ").append(classification(a.classification))
        a.relativeConditioning?.let { append(String.format(Locale.US, "; conditioning %.3g", it)) }
        val minRedundancy = a.influence.mapNotNull { it.localRedundancy }.minOrNull()
        minRedundancy?.let { append(String.format(Locale.US, "; lowest local redundancy %.2f", it)) }
        for (f in a.findings) append("\n  • ").append(finding(f))
        for (r in a.recommendations) append("\n  → ").append(recommendation(r))
    }

    private fun nullable(v: Double?): Any = v?.takeIf { it.isFinite() } ?: JSONObject.NULL

    /** Structured, additive archive field. Readers must use optional access; older archives lack it. */
    fun json(list: List<ControlGeometryAssessment.Assessment>): JSONArray = JSONArray().apply {
        for (a in list) put(JSONObject().put("model", a.model.name).put("classification", a.classification.name)
            .put("fitCount", a.fitCount).put("checkCount", a.checkCount)
            .put("effectiveFitCount", nullable(a.effectiveFitCount)).put("redundancy", a.redundancy)
            .put("relativeConditioning", nullable(a.relativeConditioning))
            .put("principalSpreadsM", JSONArray(a.principalSpreadsM().toList()))
            .put("horizontalRmsRadiusM", nullable(a.horizontalRmsRadiusM)).put("verticalSpreadM", nullable(a.verticalSpreadM))
            .put("maxCheckAmplification", nullable(a.maxCheckAmplification))
            .put("maxFootprintAmplification", nullable(a.maxFootprintAmplification))
            .put("footprintOutsideFraction", nullable(a.footprintOutsideFraction))
            .put("largestAzimuthGapDeg", nullable(a.largestAzimuthGapDeg))
            .put("influence", JSONArray().apply {
                for (i in a.influence) put(JSONObject().put("id", i.id).put("leverage", nullable(i.leverage))
                    .put("localRedundancy", nullable(i.localRedundancy)).put("nearestNeighbourM", nullable(i.nearestNeighbourM)))
            })
            .put("findings", JSONArray().apply { for (f in a.findings) put(JSONObject().put("type", f.type.name).put("ids", JSONArray(f.ids))) })
            .put("recommendations", JSONArray().apply { for (r in a.recommendations) put(JSONObject().put("type", r.type.name).put("ids", JSONArray(r.ids))) }))
    }
}
