package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Local distortion of a map projection at one geographic position, computed from the projection's own forward
 * equations by central differences (so it applies to every [SpcsProjection], including UTM via `Utm.projection`).
 *
 * - [scaleAlongParallel] k and [scaleAlongMeridian] h are the point scale factors (grid length / ellipsoid length).
 *   For a conformal projection they agree; [pointScale] is their geometric mean and [conformalityError] is |k − h| / k,
 *   which is ~10⁻¹⁰ for the conformal projections here and serves as a self-check.
 * - [convergenceDeg] γ is the meridian convergence: the angle from true (geodetic) north to grid north, positive when
 *   grid north lies clockwise (east) of true north. Grid azimuth = geodetic azimuth − γ. For transverse Mercator in the
 *   northern hemisphere γ is positive east of the central meridian.
 *
 * Accuracy: the step (2 × 10⁻⁶ rad, about 13 m) gives a relative error of about 10⁻¹⁰ in the scale factors (0.0001 ppm)
 * and about 10⁻¹⁰ rad in γ, verified against closed-form TM series and exact LCC properties. Positions must be inside the projection's valid area; a step that
 * crosses a discontinuity (for example, the UTM antimeridian) produces a large conformality error, which callers
 * should check.
 */
public class ProjectionDistortion internal constructor(
    public val latDeg: Double,
    public val lonDeg: Double,
    public val scaleAlongParallel: Double,
    public val scaleAlongMeridian: Double,
    public val convergenceDeg: Double,
) {
    public val pointScale: Double get() = sqrt(scaleAlongParallel * scaleAlongMeridian)
    public val conformalityError: Double get() = abs(scaleAlongParallel - scaleAlongMeridian) / scaleAlongParallel

    /**
     * True when k and h agree to [tolerance] (default 10⁻⁷, a thousand times the numerical noise). A larger
     * disagreement means the finite-difference stencil straddled a discontinuity (such as a zone edge or the
     * antimeridian) or the position is outside the area where the projection is well behaved; the values should then
     * not be used. This is a numerical self-check only: it does NOT establish that the position lies inside the
     * projection's intended zone, which callers must check separately (for example with the SPCS zone boundaries).
     */
    public fun isConformal(tolerance: Double = 1e-7): Boolean = conformalityError <= tolerance

    /** Scale error in parts per million, (k − 1) × 10⁶. */
    public val scalePpm: Double get() = (pointScale - 1.0) * 1e6

    public companion object {
        // Balances truncation (∝ h²) against rounding of 10⁶ m outputs (∝ ε·|E|/h).
        private const val STEP_RAD = 2e-6

        /**
         * Distortion of [projection] at ([latDeg], [lonDeg]) on [ellipsoid], which must be the projection's ellipsoid
         * (GRS80 for SPCS zones; WGS84 for `Utm.projection`). The 1 mm difference between the two in semi-minor axis
         * changes the result by less than 10⁻¹⁰.
         */
        public fun at(projection: SpcsProjection, latDeg: Double, lonDeg: Double, ellipsoid: Ellipsoid = Ellipsoid.GRS80): ProjectionDistortion {
            require(latDeg.isFinite() && lonDeg.isFinite()) { "Coordinates must be finite" }
            require(abs(latDeg) < 89.9) { "Latitude too close to a pole for finite differences" }
            val stepDeg = Math.toDegrees(STEP_RAD)
            fun f(dLat: Double, dLon: Double) = projection.forward(latDeg + dLat, lonDeg + dLon)
            val (eN, nN) = f(stepDeg, 0.0); val (eS, nS) = f(-stepDeg, 0.0)
            val (eE, nE) = f(0.0, stepDeg); val (eW, nW) = f(0.0, -stepDeg)
            val dEdPhi = (eN - eS) / (2 * STEP_RAD); val dNdPhi = (nN - nS) / (2 * STEP_RAD)
            val dEdLam = (eE - eW) / (2 * STEP_RAD); val dNdLam = (nE - nW) / (2 * STEP_RAD)
            val m = ellipsoid.meridianRadiusM(latDeg)
            val nu = ellipsoid.primeVerticalRadiusM(latDeg)
            val k = hypot(dEdLam, dNdLam) / (nu * cos(Math.toRadians(latDeg)))
            val h = hypot(dEdPhi, dNdPhi) / m
            // Grid bearing of the local true-north direction is atan2(∂E/∂φ, ∂N/∂φ) = −γ.
            val gamma = -Math.toDegrees(atan2(dEdPhi, dNdPhi))
            require(listOf(k, h, gamma).all(Double::isFinite)) { "Projection is not differentiable here" }
            require(k > 0.0 && h > 0.0) { "Point scale is not positive: the projection is degenerate here" }
            return ProjectionDistortion(latDeg, lonDeg, k, h, gamma)
        }
    }
}

/**
 * Grid ↔ ground scaling for a project area.
 *
 * The elevation factor is R / (R + h) with R the Gaussian mean radius √(M·N) at [latDeg] and h the ELLIPSOIDAL height
 * of the work (not orthometric: add the geoid height first). The combined factor is point scale × elevation factor.
 * Ground distance = grid distance / combined factor.
 *
 * A single combined factor is an approximation for the whole project: it is exact at the reference point only. The
 * error grows with distance from it (point scale varies with easting in TM, northing in LCC) and with height
 * differences across the site (1 ppm per 6.4 m of height). Callers should state the factor and the reference point,
 * and use [ProjectionDistortion] per point when the variation matters.
 */
public class GridGroundScale(
    public val pointScale: Double,
    public val ellipsoidHeightM: Double,
    public val latDeg: Double,
    ellipsoid: Ellipsoid = Ellipsoid.GRS80,
) {
    public val elevationFactor: Double
    public val combinedFactor: Double

    init {
        require(pointScale.isFinite() && pointScale > 0.0) { "Point scale must be positive" }
        require(ellipsoidHeightM.isFinite() && ellipsoidHeightM > -10_000.0) { "Height out of range" }
        require(latDeg.isFinite() && abs(latDeg) <= 90.0) { "Latitude out of range" }
        val r = sqrt(ellipsoid.meridianRadiusM(latDeg) * ellipsoid.primeVerticalRadiusM(latDeg))
        elevationFactor = r / (r + ellipsoidHeightM)
        combinedFactor = pointScale * elevationFactor
        check(combinedFactor.isFinite() && combinedFactor > 0.0) { "Combined factor is not finite and positive" }
    }

    public fun groundDistance(gridDistanceM: Double): Double {
        require(gridDistanceM.isFinite()) { "Distance must be finite" }
        return gridDistanceM / combinedFactor
    }
    public fun gridDistance(groundDistanceM: Double): Double {
        require(groundDistanceM.isFinite()) { "Distance must be finite" }
        return groundDistanceM * combinedFactor
    }

    /**
     * Scales grid coordinates about a project origin to ground coordinates (the usual "modified grid" or low-distortion
     * site grid): ground = origin + (grid − origin) / combined factor. Bearings are unchanged. The inverse is [toGrid].
     * These are local engineering coordinates, not a CRS: label them as such wherever they are exported.
     */
    public fun toGround(originEastM: Double, originNorthM: Double, eastM: Double, northM: Double): Pair<Double, Double> {
        require(originEastM.isFinite() && originNorthM.isFinite() && eastM.isFinite() && northM.isFinite()) { "Coordinates must be finite" }
        return (originEastM + (eastM - originEastM) / combinedFactor) to (originNorthM + (northM - originNorthM) / combinedFactor)
    }

    public fun toGrid(originEastM: Double, originNorthM: Double, groundEastM: Double, groundNorthM: Double): Pair<Double, Double> {
        require(originEastM.isFinite() && originNorthM.isFinite() && groundEastM.isFinite() && groundNorthM.isFinite()) { "Coordinates must be finite" }
        return (originEastM + (groundEastM - originEastM) * combinedFactor) to (originNorthM + (groundNorthM - originNorthM) * combinedFactor)
    }

    public companion object {
        /** Factor for [projection] at a reference position. */
        public fun at(projection: SpcsProjection, latDeg: Double, lonDeg: Double, ellipsoidHeightM: Double,
                      ellipsoid: Ellipsoid = Ellipsoid.GRS80): GridGroundScale =
            GridGroundScale(ProjectionDistortion.at(projection, latDeg, lonDeg, ellipsoid).pointScale, ellipsoidHeightM, latDeg, ellipsoid)
    }
}
