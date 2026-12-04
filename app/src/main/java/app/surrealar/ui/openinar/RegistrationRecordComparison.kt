package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ResidualComparison
import io.github.pennstatecs.geokit.ar.calibration.TransformComparison
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Read-only comparison of two archived calibration records ([RegistrationArchive.capture] schema, also used by
 * [RegistrationHistory] solution records). Nothing is applied, restored or written.
 *
 * Records are only compared when their model revision (id and SHA-256), anchor provenance, frame and epoch policy agree;
 * otherwise the differences are reported as reasons and no numerical comparison is made, because positions in different
 * frames or for different model revisions are not meaningfully comparable.
 *
 * The positional comparison needs no placement reconstruction: each archived residual is target − predicted, so the
 * predicted anchor-ENU position of a control's model point is target − residual. For controls whose reference id and
 * model-local point agree in both records, the difference of predictions is the displacement of that model point
 * between the two calculated registrations. Fit and check predictions are both used; roles are reported separately.
 * Heading differences combine the stored placement yaw with each solution's renderer yaw change and are wrapped, never
 * subtracted raw.
 */
internal object RegistrationRecordComparison {
    /** Same model point when the archived model-local coordinates agree within this many metres. */
    private const val SAME_LOCAL_POINT_M = 1e-6
    private val SOLUTIONS = listOf("vertical", "translation", "heading")

    enum class PairChange { ADDED, REMOVED, ROLE, WEIGHT, MODEL_POINT, REFERENCE_PROVENANCE }

    data class PairDifference(val referenceId: String, val change: PairChange, val detail: String)

    data class Residuals(val count: Int, val spatialRmsM: Double, val maxSpatialM: Double)

    data class SolutionDifference(
        val solution: String,
        /** Signed B − A wrapped final renderer yaw (placement yaw + solution yaw change), degrees; null if unknown. */
        val finalYawDifferenceDeg: Double?,
        val commonPoints: Int,
        val rmsDisplacementM: Double?,
        val maxDisplacementM: Double?,
        val maxDisplacementId: String?,
        val fitA: Residuals?, val fitB: Residuals?,
        val checkA: Residuals?, val checkB: Residuals?,
    )

    data class Result(
        val comparable: Boolean,
        /** Why the records are not comparable, or empty. */
        val reasons: List<String>,
        /** Advisory changes that do not prevent comparison. */
        val notes: List<String>,
        val pairs: List<PairDifference>,
        val solutions: List<SolutionDifference>,
        val warningsAdded: List<String>,
        val warningsRemoved: List<String>,
    )

    fun isSolutionRecord(record: JSONObject): Boolean =
        record.optString("kind").let { it != "registration_edit_event" && it != "registration_draft" } &&
            record.optJSONArray("pairs") != null && record.has("modelSha256")

    fun compare(a: JSONObject, b: JSONObject, checkpoint: () -> Unit = {}): Result {
        val reasons = ArrayList<String>()
        if (!isSolutionRecord(a) || !isSolutionRecord(b)) reasons += "Only calculated registration records can be compared"
        else {
            if (a.optInt("version", -1) != RegistrationArchive.VERSION || b.optInt("version", -1) != RegistrationArchive.VERSION)
                reasons += "Unsupported archive version"
            if (a.optString("modelId") != b.optString("modelId")) reasons += "Different model"
            else if (a.optString("modelSha256") != b.optString("modelSha256")) reasons += "Different model revision (file contents changed)"
            val anchorA = a.optJSONObject("anchor"); val anchorB = b.optJSONObject("anchor")
            if (anchorA == null || anchorB == null || !RegistrationArchive.sameProvenance(anchorA, anchorB))
                reasons += "Anchor coordinate or its provenance (frame, epoch, height, antenna) differs"
            if (a.optString("frame") != b.optString("frame")) reasons += "Different coordinate frame description"
            if (a.optString("epochPolicy") != b.optString("epochPolicy")) reasons += "Different epoch policy"
        }
        if (reasons.isNotEmpty()) return Result(false, reasons, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())

        val notes = ArrayList<String>()
        val placementA = a.optJSONObject("placement"); val placementB = b.optJSONObject("placement")
        fun number(o: JSONObject?, key: String) = o?.optDouble(key)?.takeIf { it.isFinite() }
        if (number(placementA, "scale") != number(placementB, "scale") ||
            a.optDouble("globalScale") != b.optDouble("globalScale"))
            notes += "Model scale differs between records; displacements include the scale change"
        if (number(placementA, "pitch") != number(placementB, "pitch") || number(placementA, "roll") != number(placementB, "roll"))
            notes += "Stored pitch or roll differs; yaw differences alone do not describe the rotation change"
        if (placementA?.optString("origin") != placementB?.optString("origin"))
            notes += "Placement origin preset differs"
        if (a.optJSONObject("quality")?.optJSONObject("criteria")?.toString() !=
            b.optJSONObject("quality")?.optJSONObject("criteria")?.toString())
            notes += "Quality criteria differ; pass/fail outcomes are not directly comparable"
        if (a.optString("appVersion") != b.optString("appVersion")) notes += "Calculated by different app versions"
        if (a.optInt("registrationAlgorithmVersion", 0) != b.optInt("registrationAlgorithmVersion", 0))
            notes += "Calculated by different registration algorithm versions (0 = not recorded)"

        val pairsA = pairs(a, checkpoint); val pairsB = pairs(b, checkpoint)
        val changes = ArrayList<PairDifference>()
        for ((id, p) in pairsA) {
            checkpoint()
            val q = pairsB[id]
            if (q == null) { changes += PairDifference(id, PairChange.REMOVED, p.role); continue }
            if (p.role != q.role) changes += PairDifference(id, PairChange.ROLE, "${p.role} → ${q.role}")
            if (p.weight != q.weight) changes += PairDifference(id, PairChange.WEIGHT, "${fmt(p.weight)} → ${fmt(q.weight)}")
            if (ResidualComparison.distanceM(p.local, q.local) > SAME_LOCAL_POINT_M)
                changes += PairDifference(id, PairChange.MODEL_POINT,
                    "model point moved ${fmt(ResidualComparison.distanceM(p.local, q.local))} m")
            if (!RegistrationArchive.sameProvenance(p.reference, q.reference))
                changes += PairDifference(id, PairChange.REFERENCE_PROVENANCE, "survey coordinate or provenance changed")
        }
        for ((id, q) in pairsB) if (id !in pairsA) changes += PairDifference(id, PairChange.ADDED, q.role)

        val solutions = SOLUTIONS.mapNotNull { name ->
            val sa = a.optJSONObject(name) ?: return@mapNotNull null
            val sb = b.optJSONObject(name) ?: return@mapNotNull null
            solution(name, sa, sb, placementA, placementB, pairsA, pairsB, checkpoint)
        }
        val warningsA = strings(a.optJSONArray("warnings")); val warningsB = strings(b.optJSONArray("warnings"))
        return Result(true, emptyList(), notes, changes, solutions,
            warningsB.filterNot { it in warningsA }, warningsA.filterNot { it in warningsB })
    }

    private class ArchivedPair(val role: String, val weight: Double, val local: CalibrationPoint, val target: CalibrationPoint,
        val reference: JSONObject)

    private fun point(a: JSONArray) = CalibrationPoint(a.getDouble(0), a.getDouble(1), a.getDouble(2))

    private fun pairs(record: JSONObject, checkpoint: () -> Unit): Map<String, ArchivedPair> {
        val array = record.getJSONArray("pairs")
        val out = LinkedHashMap<String, ArchivedPair>()
        for (i in 0 until array.length()) {
            checkpoint()
            val row = array.getJSONObject(i)
            val reference = row.getJSONObject("reference")
            val id = reference.getString("id")
            require(out.put(id, ArchivedPair(row.getString("role"), row.getDouble("weight"), point(row.getJSONArray("local")),
                point(row.getJSONArray("targetEnu")), reference)) == null) { "Duplicate archived control" }
        }
        return out
    }

    private fun residuals(report: JSONObject?): Map<String, CalibrationPoint> {
        val points = report?.optJSONArray("points") ?: return emptyMap()
        return (0 until points.length()).associate { i ->
            val p = points.getJSONObject(i); p.getString("id") to point(p.getJSONArray("enu"))
        }
    }

    private fun summary(report: JSONObject?): Residuals? = report?.takeIf { it.has("spatialRmsM") }?.let {
        Residuals(it.optJSONArray("points")?.length() ?: 0, it.getDouble("spatialRmsM"), it.getDouble("maxSpatialM"))
    }

    private fun solution(name: String, a: JSONObject, b: JSONObject, placementA: JSONObject?, placementB: JSONObject?,
        pairsA: Map<String, ArchivedPair>, pairsB: Map<String, ArchivedPair>, checkpoint: () -> Unit): SolutionDifference {
        fun predictions(s: JSONObject, pairs: Map<String, ArchivedPair>): Map<String, CalibrationPoint> {
            val r = residuals(s.optJSONObject("fit")) + residuals(s.optJSONObject("check"))
            return r.mapNotNull { (id, delta) ->
                val p = pairs[id] ?: return@mapNotNull null
                id to CalibrationPoint(p.target.eastM - delta.eastM, p.target.northM - delta.northM, p.target.upM - delta.upM)
            }.toMap()
        }
        val pa = predictions(a, pairsA); val pb = predictions(b, pairsB)
        val common = pa.keys.filter { id ->
            id in pb && ResidualComparison.distanceM(pairsA.getValue(id).local, pairsB.getValue(id).local) <= SAME_LOCAL_POINT_M
        }.sorted()
        var max: Double? = null; var maxId: String? = null; var sum = 0.0
        for (id in common) {
            checkpoint()
            val d = ResidualComparison.distanceM(pa.getValue(id), pb.getValue(id))
            sum = hypot(sum, d)
            if (max == null || d > max) { max = d; maxId = id }
        }
        fun finalYaw(placement: JSONObject?, s: JSONObject): Double? {
            val yaw = placement?.optDouble("yaw")?.takeIf { it.isFinite() } ?: return null
            val delta = s.optDouble("rendererYawDelta").takeIf { it.isFinite() } ?: return null
            return yaw + delta
        }
        val ya = finalYaw(placementA, a); val yb = finalYaw(placementB, b)
        return SolutionDifference(name, if (ya != null && yb != null) TransformComparison.wrap(yb - ya) else null,
            common.size, if (common.isEmpty()) null else sum / sqrt(common.size.toDouble()), max, maxId,
            summary(a.optJSONObject("fit")), summary(b.optJSONObject("fit")),
            summary(a.optJSONObject("check")), summary(b.optJSONObject("check")))
    }

    private fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }
    private fun fmt(v: Double) = String.format(Locale.US, "%.4f", v)

    fun format(r: Result): String = buildString {
        appendLine("Read-only comparison of two calculated registrations (A = selected, B = compared). Nothing is applied or restored.")
        if (!r.comparable) {
            appendLine(); appendLine("Not meaningfully comparable:")
            r.reasons.forEach { appendLine("• $it") }
            return@buildString
        }
        if (r.notes.isNotEmpty()) { appendLine(); r.notes.forEach { appendLine("• $it") } }
        appendLine(); appendLine("Control changes")
        if (r.pairs.isEmpty()) appendLine("• none")
        r.pairs.forEach { appendLine("• ${it.referenceId}: ${it.change.name.lowercase(Locale.US).replace('_', ' ')} (${it.detail})") }
        for (s in r.solutions) {
            appendLine(); appendLine("${s.solution.replaceFirstChar { it.uppercase(Locale.US) }} solution")
            s.finalYawDifferenceDeg?.let { appendLine(String.format(Locale.US, "• Final yaw change B − A: %+.4f°", it)) }
            if (s.commonPoints == 0) appendLine("• No common model points with residuals; positions not compared")
            else appendLine(String.format(Locale.US, "• Model-point displacement over %d common controls: RMS %.4f m, max %.4f m (%s)",
                s.commonPoints, s.rmsDisplacementM, s.maxDisplacementM, s.maxDisplacementId))
            fun res(label: String, x: Residuals?, y: Residuals?) {
                if (x == null && y == null) return
                fun one(v: Residuals?) = v?.let { String.format(Locale.US, "RMS %.4f / max %.4f m (n=%d)", it.spatialRmsM, it.maxSpatialM, it.count) } ?: "unavailable"
                appendLine("• $label: A ${one(x)}; B ${one(y)}")
            }
            res("Fit residuals", s.fitA, s.fitB)
            res("Independent checks", s.checkA, s.checkB)
        }
        if (r.warningsAdded.isNotEmpty() || r.warningsRemoved.isNotEmpty()) {
            appendLine(); appendLine("Diagnostic changes")
            r.warningsAdded.forEach { appendLine("+ $it") }
            r.warningsRemoved.forEach { appendLine("− $it") }
        }
        appendLine()
        append("Fit residuals describe agreement with the controls used, not field accuracy. Independent checks are the evidence; reobserve them in the field before relying on either registration.")
    }
}
