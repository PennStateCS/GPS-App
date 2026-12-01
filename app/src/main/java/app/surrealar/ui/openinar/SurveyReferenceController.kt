package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import app.surrealar.coords.StoredDatum
import io.github.pennstatecs.geokit.validation.LatLonValidation
import app.surrealar.domain.model.validCoordinateEpochOrNull
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.gnss.model.Provider

/**
 * First-stage surveyed reference workflow. No implicit datum or epoch transformation.
 * The application stores ellipsoidal altitude separately from orthometric altitude.
 * Only explicit app-WGS84 provenance is accepted. Short-duration static-site use\n * requires explicit acknowledgement; no actual epoch propagation is performed.
 * Accuracy metadata is not proof of survey certification.
 */
internal class SurveyReferenceController(
    private val anchor: CoordinateEntity,
    val modelRevision: String,
    altitudeMode: String
) {
    init {
        require(!AltitudePolicy.choose(altitudeMode, anchor.altitude, anchor.verticalAccuracyM).onTerrain) {
            "Registration requires a stored-height anchor"
        }
        require(basicIssue(anchor) == null) { basicIssue(anchor) ?: "Invalid anchor" }
        require(anchor.captureMethod?.lowercase(java.util.Locale.US) != "external_gnss_reference_unconfirmed") {
            "Anchor position reference is unconfirmed"
        }
    }

    val origin = LocalEnu(anchor.latitude, anchor.longitude, anchor.altitude)
    val frameId = "anchor:${anchor.id}:${anchor.latitude}:${anchor.longitude}:${anchor.altitude}:${anchor.sourceFrame}:${anchor.coordinateEpoch}"
    val manager = ControlPointCorrespondenceManager(modelRevision, frameId)
    private val references = linkedMapOf<String, CoordinateEntity>()

    fun issue(point: CoordinateEntity): String? {
        basicIssue(point)?.let { return it }
        if (epochGapDays(point) > MAX_STATIC_GAP_DAYS) return "Epoch differs by more than 7 days; common-epoch propagation required"
        if (point.provider != Provider.EXTERNAL_TCP && point.provider != Provider.EXTERNAL_BT)
            return "Not a recorded external GNSS observation"
        if (point.captureMethod?.lowercase(java.util.Locale.US) !in setOf("external_gnss", "external_gnss_pole_tip"))
            return "Survey capture provenance unavailable"
        if (!validAccuracy(point.horizontalAccuracyM) || !validAccuracy(point.verticalAccuracyM))
            return "Horizontal or vertical accuracy unavailable or invalid"
        return null
    }

    fun pair(selection: MeshSnapping.Selection, reference: CoordinateEntity,
        role: ControlPointCorrespondenceManager.Role, acknowledgeStaticEpoch: Boolean = false,
        resolveSource: ((io.github.pennstatecs.geokit.models.mesh.MeshPoint) -> CalibrationPoint)? = null,
        weight: Double = 1.0) {
        require(issue(reference) == null) { issue(reference) ?: "Invalid reference" }
        require(epochGapDays(reference) == 0.0 || acknowledgeStaticEpoch) {
            "Acknowledge static-site epoch approximation first"
        }
        val enu = origin.toEnu(reference.latitude, reference.longitude, reference.altitude)
        manager.add(reference.id, selection, CalibrationPoint(enu[0],enu[1],enu[2]),frameId,role, weight = weight, resolveSource = resolveSource)
        references[reference.id] = reference
    }

    fun epochGapDays(point: CoordinateEntity): Double =
        kotlin.math.abs((point.coordinateEpoch ?: Double.POSITIVE_INFINITY) -
            requireNotNull(anchor.coordinateEpoch)) * 366.0

    fun reference(id: String): CoordinateEntity? = references[id]

    fun remove(id: String): Boolean {
        val removed = manager.remove(id)
        references.remove(id)
        return removed
    }

    fun clear() {
        manager.clear()
        references.clear()
    }

    fun changeRole(id: String, role: ControlPointCorrespondenceManager.Role): Boolean =
        manager.changeRole(id, role)

    fun changeWeight(id: String, weight: Double): Boolean =
        manager.changeWeight(id, weight)

    /** Fail closed after coordinate edits/deletion; model-placement edits alone need not clear local selections. */
    fun isCurrent(currentAnchor: CoordinateEntity, revision: String,
        altitudeMode: String, points: List<CoordinateEntity>): Boolean =
        revision == modelRevision && samePosition(anchor,currentAnchor) &&
            !AltitudePolicy.choose(altitudeMode,currentAnchor.altitude,currentAnchor.verticalAccuracyM).onTerrain &&
            references.values.all { previous ->
                points.firstOrNull { it.id == previous.id }?.let {
                    samePosition(previous,it) && issue(it) == null &&
                        previous.horizontalAccuracyM == it.horizontalAccuracyM &&
                        previous.verticalAccuracyM == it.verticalAccuracyM &&
                        previous.provider == it.provider && previous.captureMethod == it.captureMethod
                } == true
            }

    private fun samePosition(a: CoordinateEntity,b: CoordinateEntity) =
        a.id == b.id && a.latitude == b.latitude && a.longitude == b.longitude &&
            a.altitude == b.altitude && a.crsEpsg == b.crsEpsg &&
            a.sourceFrame == b.sourceFrame && a.coordinateEpoch == b.coordinateEpoch &&
            a.captureMethod == b.captureMethod && a.antennaHeightM == b.antennaHeightM &&
            a.receiverFrame == b.receiverFrame

    companion object {
        const val MAX_STATIC_GAP_DAYS = 7.0
        private fun validAccuracy(value: Double?): Boolean =
            value != null && value.isFinite() && value > 0 && value < 999

        /** The one alias policy for reference frames accepted for registration. */
        internal val ACCEPTED_SOURCE_FRAMES =
            setOf(FrameTokens.WGS84_AS_ITRF2014, FrameTokens.ITRF2014)

        private fun basicIssue(point: CoordinateEntity): String? = when {
            point.id.isBlank() -> "Missing reference ID"
            !LatLonValidation.isValidLatitude(point.latitude) ||
                !LatLonValidation.isValidLongitude(point.longitude) -> "Invalid geographic coordinates"
            !point.altitude.isFinite() -> "Missing ellipsoidal height"
            // wgs84-as-itrf2014 and itrf2014 are the same realization under two tokens, and the
            // geometry library treats them as aliases (PreparedReferenceReader's coordinatesFrame
            // rule). Anything else, including a bare "wgs84" or any other datum, still fails.
            point.crsEpsg !in setOf(4326,4979) ||
                !StoredDatum.hasConsistentFrame(point.crsEpsg,point.sourceFrame) ||
                point.sourceFrame !in ACCEPTED_SOURCE_FRAMES -> "Unsupported or unknown coordinate frame"
            validCoordinateEpochOrNull(point.coordinateEpoch) == null -> "Unknown coordinate epoch"
            else -> null
        }
    }
}
