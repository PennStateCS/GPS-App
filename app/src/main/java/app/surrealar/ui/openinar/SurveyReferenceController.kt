package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import app.surrealar.domain.model.validCoordinateEpochOrNull
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.gnss.model.Provider

/**
 * First-stage surveyed reference workflow. No implicit datum or epoch transformation.
 * The application stores ellipsoidal altitude separately from orthometric altitude.
 * Only explicit app-WGS84 provenance is accepted; matching epochs are mandatory.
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
        if (point.coordinateEpoch != anchor.coordinateEpoch) return "Coordinate epoch differs; normalize to a common epoch first"
        if (point.provider != Provider.EXTERNAL_TCP && point.provider != Provider.EXTERNAL_BT)
            return "Not a recorded external GNSS observation"
        if (point.captureMethod?.lowercase(java.util.Locale.US) !in setOf("external_gnss", "external_gnss_pole_tip"))
            return "Survey capture provenance unavailable"
        if (!validAccuracy(point.horizontalAccuracyM) || !validAccuracy(point.verticalAccuracyM))
            return "Horizontal or vertical accuracy unavailable or invalid"
        return null
    }

    fun pair(selection: ModelCorrespondenceGeometry.Selection, reference: CoordinateEntity,
        role: ControlPointCorrespondenceManager.Role) {
        require(issue(reference) == null) { issue(reference) ?: "Invalid reference" }
        val enu = origin.toEnu(reference.latitude, reference.longitude, reference.altitude)
        manager.add(reference.id, selection, CalibrationPoint(enu[0],enu[1],enu[2]),frameId,role)
        references[reference.id] = reference
    }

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
        private fun validAccuracy(value: Double?): Boolean =
            value != null && value.isFinite() && value > 0 && value < 999

        private fun basicIssue(point: CoordinateEntity): String? = when {
            point.id.isBlank() -> "Missing reference ID"
            !point.latitude.isFinite() || point.latitude !in -90.0..90.0 ||
                !point.longitude.isFinite() || point.longitude !in -180.0..180.0 -> "Invalid geographic coordinates"
            !point.altitude.isFinite() -> "Missing ellipsoidal height"
            point.crsEpsg !in setOf(4326,4979) ||
                point.sourceFrame != FrameTokens.WGS84_AS_ITRF2014 -> "Unsupported or unknown coordinate frame"
            validCoordinateEpochOrNull(point.coordinateEpoch) == null -> "Unknown coordinate epoch"
            else -> null
        }
    }
}
