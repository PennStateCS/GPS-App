package io.github.pennstatecs.geokit.ar.accuracy

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import kotlin.math.hypot

/**
 * How far ARCore's camera position (Earth `cameraGeospatialPose`) is from the GNSS fix: the WGS84
 * geodesic north/east offset from the fix to ARCore's position, its length and bearing, and the
 * vertical difference of camera heights.
 *
 * Vertical compares camera altitudes: ARCore's camera altitude minus (GNSS ellipsoidal height −
 * antenna height above the camera). Both are WGS84 ellipsoidal heights.
 */
public data class ArGnssOffset(
    /** Metres north / east from the GNSS position to ARCore's camera position. */
    val northM: Double,
    val eastM: Double,
    /** Horizontal distance, metres (hypot of [northM], [eastM]). */
    val horizontalM: Double,
    /** Compass bearing (°) from the GNSS position to ARCore's camera position. */
    val bearingDeg: Double,
    /** ARCore camera altitude − GNSS camera altitude (m); null without both heights. */
    val verticalM: Double?,
) {
    public companion object {
        /** Null when either position is not finite. */
        public fun compute(
            arLat: Double, arLon: Double, arAlt: Double?,
            gnssLat: Double, gnssLon: Double, gnssEllipsoidalM: Double?,
            antennaAboveCameraM: Double,
        ): ArGnssOffset? {
            if (!arLat.isFinite() || !arLon.isFinite() || !gnssLat.isFinite() || !gnssLon.isFinite()) return null
            // WGS84 geodesic from the GNSS fix to ARCore's camera position.
            val ne = Geodesic.northEastDeltaM(gnssLat, gnssLon, arLat, arLon)
            val h = hypot(ne.northM, ne.eastM)
            val bearing = Geodesic.initialBearingDeg(gnssLat, gnssLon, arLat, arLon)
            val v = if (arAlt != null && arAlt.isFinite() && gnssEllipsoidalM != null && gnssEllipsoidalM.isFinite())
                arAlt - (gnssEllipsoidalM - antennaAboveCameraM) else null
            return ArGnssOffset(ne.northM, ne.eastM, h, bearing, v)
        }
    }
}

/** A rough AR placement error estimate from ARCore's own accuracy estimates (not a measurement). */
public object ArPlacementError {
    /**
     * Rough sideways placement error estimate (m) of a model [distanceM] away: ARCore's horizontal accuracy plus
     * the heading accuracy's lever, h + d·tan(yaw). It is neither a worst case nor a confidence bound (the two
     * terms have different statistical meanings and are simply added), and it says nothing about GNSS error,
     * the antenna-to-camera offset or timing. Null when any input is not finite, the horizontal accuracy or the
     * distance is negative, or the yaw accuracy is outside [0°, 90°) (tan has no meaningful value there).
     */
    public fun expectedErrorM(horizontalAccuracyM: Double, yawAccuracyDeg: Double, distanceM: Double): Double? {
        if (!horizontalAccuracyM.isFinite() || !yawAccuracyDeg.isFinite() || !distanceM.isFinite()) return null
        if (horizontalAccuracyM < 0.0 || yawAccuracyDeg < 0.0 || yawAccuracyDeg >= 90.0 || distanceM < 0.0) return null
        return horizontalAccuracyM + distanceM * kotlin.math.tan(Math.toRadians(yawAccuracyDeg))
    }
}
