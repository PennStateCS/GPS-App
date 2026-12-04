package io.github.pennstatecs.geokit.survey

import io.github.pennstatecs.geokit.geometry.GeometricFit
import io.github.pennstatecs.geokit.geometry.Vector3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * An angular deviation and the corresponding linear deviation over [overLengthM]: the offset that the angle produces
 * at that distance (L · tan θ), which is how construction tolerances are usually stated (for example, mm per m).
 */
public class AngularDeviation internal constructor(public val deviationDeg: Double, public val overLengthM: Double) {
    public val linearDeviationM: Double get() = overLengthM * kotlin.math.tan(Math.toRadians(deviationDeg))
    public fun within(maxLinearM: Double): Boolean = linearDeviationM <= maxLinearM
}

/** Levelness of a set of points: best-fit plane tilt and spread of heights. */
public class Levelness internal constructor(
    /** Tilt of the best-fit plane from horizontal (angle between its normal and up), degrees. */
    public val tiltDeg: Double,
    /** Downhill direction of the plane as a bearing from +north (+Y) clockwise, degrees; null when exactly level. */
    public val downhillBearingDeg: Double?,
    /** Highest minus lowest point height along up. */
    public val heightRangeM: Double,
    /** RMS of point distances from the best-fit plane (flatness, independent of tilt). */
    public val flatnessRmsM: Double,
    /** Largest |distance| from the best-fit plane. */
    public val flatnessMaxM: Double,
)

/**
 * Geometric construction checks on measured directions and points in one right-handed metre frame (up = [Vector3.Z]
 * unless given). Directions are lines: their sign does not matter. These describe measured geometry; whether a result
 * meets a specification depends on the specification's own definition (some define parallelism as an offset band,
 * not an angle).
 */
public object ConstructionChecks {
    /** Angle between two lines, 0–90°, with linear deviation over [overLengthM]. */
    public fun parallelism(a: Vector3, b: Vector3, overLengthM: Double = 1.0): AngularDeviation =
        AngularDeviation(lineAngleDeg(a, b), length(overLengthM))

    /** Deviation of the angle between two lines from 90°, 0–90°. */
    public fun perpendicularity(a: Vector3, b: Vector3, overLengthM: Double = 1.0): AngularDeviation =
        AngularDeviation(complementDeg(a, b), length(overLengthM))

    /** Deviation of a line from horizontal (0–90°). */
    public fun horizontality(direction: Vector3, up: Vector3 = Vector3.Z, overLengthM: Double = 1.0): AngularDeviation =
        AngularDeviation(complementDeg(direction, up), length(overLengthM))

    /** Deviation of a line from vertical (plumb), 0–90°. */
    public fun plumbness(direction: Vector3, up: Vector3 = Vector3.Z, overLengthM: Double = 1.0): AngularDeviation =
        AngularDeviation(lineAngleDeg(direction, up), length(overLengthM))

    /** Levelness of at least three non-collinear points. Bearing assumes +Y is north and +X east. */
    public fun levelness(points: List<Vector3>, up: Vector3 = Vector3.Z): Levelness {
        require(points.size >= 3) { "Levelness needs at least three points" }
        val u = up.unit()
        val fit = GeometricFit.plane(points)
        var n = fit.plane.normal
        if ((n dot u) < 0) n = -n
        val tilt = lineAngleDeg(n, u)
        // Downhill: the horizontal component of the normal points downhill (the plane drops in that direction).
        val h = n - u * (n dot u)
        val bearing = if (h.norm == 0.0) null else Math.toDegrees(atan2(h.x, h.y)).let { if (it < 0) it + 360 else it }
        val heights = points.map { it dot u }
        return Levelness(tilt, bearing, heights.max() - heights.min(), fit.rmsDistance, fit.maxDistance)
    }

    /** Angle between lines a and b in [0°, 90°], from atan2(|a × b|, |a · b|) (accurate at small and right angles). */
    private fun lineAngleDeg(a: Vector3, b: Vector3): Double {
        val ua = a.unit(); val ub = b.unit()
        val c = ua.cross(ub)
        return Math.toDegrees(atan2(hypot(hypot(c.x, c.y), c.z), abs(ua dot ub)))
    }

    /** 90° minus the line angle, computed directly as atan2(|a · b|, |a × b|) to avoid cancellation near 90°. */
    private fun complementDeg(a: Vector3, b: Vector3): Double {
        val ua = a.unit(); val ub = b.unit()
        val c = ua.cross(ub)
        return Math.toDegrees(atan2(abs(ua dot ub), hypot(hypot(c.x, c.y), c.z)))
    }

    private fun length(l: Double): Double { require(l.isFinite() && l >= 0) { "Length must be finite and non-negative" }; return l }
}
