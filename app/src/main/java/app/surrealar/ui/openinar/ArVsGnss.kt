package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.accuracy.ArGnssOffset
import io.github.pennstatecs.geokit.ar.accuracy.ArPlacementError
import io.github.pennstatecs.geokit.ar.accuracy.LocalizationAccuracy

/**
 * How far ARCore's idea of where the camera is (Earth `cameraGeospatialPose`) is from the GNSS feed's
 * fix: a measured AR-versus-GNSS disagreement, not a placement accuracy. It indicates ARCore's
 * localization error only when the GNSS fix is itself accurate (RTK Fixed) and the user stands still.
 *
 * With an RTK FIX the fix is typically cm-level, so the horizontal offset then approximates ARCore's
 * localization error (plus the antenna-to-tablet lever arm, which the user keeps small by holding the tablet near
 * the pole). Vertical compares camera altitudes: the antenna height minus "Antenna Height Above
 * Tablet". Only meaningful when standing still (the fix and the camera pose are sampled at slightly
 * different instants), so [speedMps] is carried for the reader.
 *
 * The maths is geokit-ar's ArGnssOffset; this adds ARCore's accuracy context and the grade.
 * Pure (no ARCore types) → unit-tested.
 */
data class ArVsGnss(
    /** Horizontal distance ARCore↔GNSS, metres. */
    val horizontalM: Double,
    /** Compass bearing (°) from the GNSS position to where ARCore thinks the camera is. */
    val bearingDeg: Double,
    /** ARCore camera altitude − GNSS camera altitude (m); null without both heights. */
    val verticalM: Double?,
    /** ARCore's own horizontal (68 % radius, as ARCore reports it) / yaw accuracy estimates at this moment. */
    val arHAccM: Double?,
    val arYawAccDeg: Double?,
    /** Rough sideways error estimate at the farthest anchored model (ArPlacementError), and that distance. */
    val farthestModelM: Double?,
    val expectedErrAtFarthestM: Double?,
    val speedMps: Double?,
) {
    /** Short label for the debug panel / logs: GOOD ≤ 0.5 m, FAIR ≤ 2 m, else POOR. */
    val grade: String get() = when {
        horizontalM <= 0.5 -> "GOOD"
        horizontalM <= 2.0 -> "FAIR"
        else -> "POOR"
    }

    companion object {
        fun compute(
            arLat: Double, arLon: Double, arAlt: Double?,
            gnssLat: Double, gnssLon: Double, gnssEllipsoidalM: Double?,
            antennaAboveCameraM: Double,
            arHAccM: Double?, arYawAccDeg: Double?,
            farthestModelM: Double?, speedMps: Double?,
        ): ArVsGnss? {
            // WGS84 geodesic offset + camera-height difference (geokit-ar); null for non-finite positions.
            val o = ArGnssOffset.compute(arLat, arLon, arAlt, gnssLat, gnssLon, gnssEllipsoidalM, antennaAboveCameraM)
                ?: return null
            val hAcc = arHAccM?.takeIf { LocalizationAccuracy.isValid(it) }
            val yaw = arYawAccDeg?.takeIf { LocalizationAccuracy.isValid(it) }
            val err = if (hAcc != null && yaw != null && farthestModelM != null)
                ArPlacementError.expectedErrorM(hAcc, yaw, farthestModelM) else null
            return ArVsGnss(o.horizontalM, o.bearingDeg, o.verticalM, hAcc, yaw, farthestModelM, err, speedMps)
        }
    }
}
