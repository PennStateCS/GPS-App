package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.json.JSONObject

/**
 * What a provenance or placement change means for an archived registration record. The aim is to avoid discarding
 * reusable control information when only a calculated solution has become obsolete.
 *
 * This explains; it does not relax anything. [RegistrationArchive.restore] still refuses any anchor or reference
 * provenance change, so a record with [Impact.RECONFIRM_CONTROLS] or [Impact.RECALCULATE] caused by provenance is
 * re-created by pairing again, not restored.
 *
 * Classification (most severe first):
 * - [Impact.NOT_APPLICABLE]: model bytes or model link changed, or the model or anchor is missing. Archived model-local
 *   points may no longer lie on the same geometry, so neither correspondences nor the solution apply.
 * - [Impact.RECONFIRM_CONTROLS]: a reference was deleted, or its position, antenna height, frame, epoch or measurement
 *   method changed.
 *   That control's target moved or its basis changed; confirm it still marks the same feature. Other controls remain
 *   reusable.
 * - [Impact.RECALCULATE]: the anchor's position or basis changed, or the stored model placement differs from the one the
 *   solution was calculated against. The solution is obsolete; the model-point correspondences remain meaningful.
 * - [Impact.METADATA_ONLY]: only accuracy, RTK status or capture time changed. Positions and residuals are unaffected,
 *   but relative weights chosen from the old accuracy may deserve review.
 * - [Impact.NONE].
 */
internal object RegistrationProvenanceImpact {
    enum class Field { POSITION, ANTENNA_HEIGHT, FRAME, EPOCH, MEASUREMENT_METHOD, ACCURACY_METADATA, CAPTURE_TIME, OTHER }
    enum class Impact { NOT_APPLICABLE, RECONFIRM_CONTROLS, RECALCULATE, METADATA_ONLY, NONE }

    private val FIELDS = mapOf(
        "latitude" to Field.POSITION, "longitude" to Field.POSITION, "ellipsoidalHeightM" to Field.POSITION,
        "antennaHeightM" to Field.ANTENNA_HEIGHT,
        "crs" to Field.FRAME, "frame" to Field.FRAME, "receiverFrame" to Field.FRAME,
        "epoch" to Field.EPOCH,
        "provider" to Field.MEASUREMENT_METHOD, "captureMethod" to Field.MEASUREMENT_METHOD,
        "hAccuracyM" to Field.ACCURACY_METADATA, "vAccuracyM" to Field.ACCURACY_METADATA,
        "rtkStatus" to Field.ACCURACY_METADATA, "timestamp" to Field.CAPTURE_TIME,
    )
    private val METADATA = setOf(Field.ACCURACY_METADATA, Field.CAPTURE_TIME)

    /** Fields whose values differ between an archived provenance object and the current one (exact value comparison,
     * as [RegistrationArchive.sameProvenance]). A key present in only one counts as [Field.OTHER] unless known. */
    fun changedFields(saved: JSONObject, current: JSONObject): Set<Field> {
        val keys = saved.keys().asSequence().toSet() + current.keys().asSequence().toSet()
        return keys.filterNot { k ->
            saved.has(k) && current.has(k) && RegistrationArchive.sameProvenance(
                JSONObject().put(k, saved.get(k)), JSONObject().put(k, current.get(k)))
        }.mapTo(LinkedHashSet()) { FIELDS[it] ?: Field.OTHER }
    }

    fun anchorImpact(fields: Set<Field>): Impact = when {
        fields.isEmpty() -> Impact.NONE
        METADATA.containsAll(fields) -> Impact.METADATA_ONLY
        else -> Impact.RECALCULATE
    }

    fun referenceImpact(fields: Set<Field>): Impact = when {
        fields.isEmpty() -> Impact.NONE
        METADATA.containsAll(fields) -> Impact.METADATA_ONLY
        else -> Impact.RECONFIRM_CONTROLS
    }

    /** [Impact.RECALCULATE] when the archived placement (the [RegistrationArchive.capture] schema) differs from
     * [current]; [Impact.NONE] when equal or when the record has no placement (drafts are covered by generations). */
    fun placementImpact(record: JSONObject, current: ModelPlacement): Impact {
        val p = record.optJSONObject("placement") ?: return Impact.NONE
        fun same(key: String, v: Float) = p.optDouble(key).let { it.isFinite() && it == v.toDouble() }
        fun sameVector(key: String, x: Float, y: Float, z: Float) = p.optJSONArray(key)?.let { a ->
            a.length() == 3 && a.optDouble(0) == x.toDouble() && a.optDouble(1) == y.toDouble() && a.optDouble(2) == z.toDouble()
        } == true
        val equal = same("scale", current.scale) && same("yaw", current.yawDeg) && same("pitch", current.pitchDeg) &&
            same("roll", current.rollDeg) && same("verticalOffsetM", current.verticalOffsetM) &&
            p.optString("origin") == current.placementOrigin.name &&
            sameVector("originOffset", current.originOffsetXM, current.originOffsetYM, current.originOffsetZM) &&
            sameVector("moveEnu", current.moveEastM, current.moveNorthM, current.moveUpM)
        return if (equal) Impact.NONE else Impact.RECALCULATE
    }

    fun worst(impacts: Iterable<Impact>): Impact = impacts.minByOrNull { it.ordinal } ?: Impact.NONE

    fun explanation(impact: Impact): String = when (impact) {
        Impact.NOT_APPLICABLE -> "model or anchor no longer matches; correspondences and solution do not apply"
        Impact.RECONFIRM_CONTROLS -> "a survey point moved, changed basis or was deleted; re-confirm those controls, others are reusable"
        Impact.RECALCULATE -> "anchor or saved placement changed; solution obsolete, model-point correspondences still meaningful"
        Impact.METADATA_ONLY -> "only accuracy or capture-time metadata changed; review relative weights"
        Impact.NONE -> "no relevant change detected"
    }
}
