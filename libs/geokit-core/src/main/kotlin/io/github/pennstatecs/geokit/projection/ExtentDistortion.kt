package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.local.LocalEnu
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The local affine approximation of "projected grid coordinates → local east/north/up" about one reference point, and
 * the exact map it approximates.
 *
 * Approximation (what a single placement transform can do): about the reference (E₀, N₀, h₀),
 *
 *     east  = ( cos γ·ΔE + sin γ·ΔN) / c
 *     north = (−sin γ·ΔE + cos γ·ΔN) / c
 *     up    = h − h₀
 *
 * with γ the meridian convergence and c the combined (point × elevation) factor at the reference. Exact: inverse
 * projection to latitude/longitude, then geodetic → ENU about the reference ([LocalEnu]). The difference is the error of
 * a rigid-plus-scale placement and is made of scale variation across the extent, convergence variation, elevation
 * factor variation with height, and earth curvature (the tangent plane departs from the ellipsoid by ≈ d²/2R).
 *
 * Heights are ELLIPSOIDAL. No geoid or datum transformation is applied.
 *
 * Elevation scaling ([ElevationScaling]): the conventional single elevation factor R/(R + h₀) with R = √(M·N) is not
 * exact at height, because a horizontal ENU length at h₀ grows by (N + h₀)/N east-west and (M + h₀)/M north-south.
 * The difference is h₀·(1/√(MN) − 1/N) relative, ≈ 1.6·10⁻⁷ at h₀ = 300 m on the equator (falling as cos²φ), i.e.
 * 0.16 mm per kilometre. [ElevationScaling.ANISOTROPIC] removes it; the approximation is then affine rather than a
 * similarity in plan.
 */
public class GridLocalApproximation(
    public val projection: SpcsProjection,
    public val referenceEastM: Double,
    public val referenceNorthM: Double,
    public val referenceHeightM: Double,
    public val ellipsoid: Ellipsoid = Ellipsoid.GRS80,
    public val elevationScaling: ElevationScaling = ElevationScaling.GAUSSIAN_MEAN_RADIUS,
) {
    public val reference: GeodeticPosition
    public val distortion: ProjectionDistortion
    public val scale: GridGroundScale
    public val convergenceRad: Double
    private val enu: LocalEnu
    private val cosG: Double
    private val sinG: Double
    /** Divisors grid → ENU east and north (both the combined factor for GAUSSIAN_MEAN_RADIUS). */
    private val cEast: Double
    private val cNorth: Double

    init {
        require(referenceEastM.isFinite() && referenceNorthM.isFinite() && referenceHeightM.isFinite()) { "Reference must be finite" }
        val (lat, lon) = requireNotNull(ProjectionMethod.inverse(projection, referenceEastM, referenceNorthM)) { "No inverse for ${projection.method}" }
        reference = GeodeticPosition(lat, lon, referenceHeightM)
        distortion = ProjectionDistortion.at(projection, lat, lon, ellipsoid)
        scale = GridGroundScale(distortion.pointScale, referenceHeightM, lat, ellipsoid)
        convergenceRad = Math.toRadians(distortion.convergenceDeg)
        cosG = cos(convergenceRad); sinG = sin(convergenceRad)
        enu = LocalEnu(lat, lon, referenceHeightM, ellipsoid)
        if (elevationScaling == ElevationScaling.GAUSSIAN_MEAN_RADIUS) { cEast = scale.combinedFactor; cNorth = scale.combinedFactor } else {
            val m = ellipsoid.meridianRadiusM(lat); val n = ellipsoid.primeVerticalRadiusM(lat)
            cEast = distortion.pointScale * n / (n + referenceHeightM); cNorth = distortion.pointScale * m / (m + referenceHeightM)
        }
    }

    /** The approximation as an affine map from (E − E₀, N − N₀, h − h₀) to (east, north, up). */
    public fun localAffine(): Affine3 {
        return Affine3(doubleArrayOf(cosG / cEast, sinG / cEast, 0.0, -sinG / cNorth, cosG / cNorth, 0.0, 0.0, 0.0, 1.0), Vector3.ZERO)
    }

    public fun approximateEnu(eastM: Double, northM: Double, heightM: Double): Vector3 {
        val de = eastM - referenceEastM; val dn = northM - referenceNorthM
        return Vector3((cosG * de + sinG * dn) / cEast, (-sinG * de + cosG * dn) / cNorth, heightM - referenceHeightM)
    }

    public fun exactEnu(eastM: Double, northM: Double, heightM: Double): Vector3 {
        val (lat, lon) = requireNotNull(ProjectionMethod.inverse(projection, eastM, northM)) { "No inverse for ${projection.method}" }
        val e = enu.toEnu(lat, lon, heightM)
        return Vector3(e[0], e[1], e[2])
    }

    /** approximate − exact, metres in ENU. */
    public fun error(eastM: Double, northM: Double, heightM: Double): Vector3 =
        approximateEnu(eastM, northM, heightM) - exactEnu(eastM, northM, heightM)
}

/** How the approximation scales horizontal lengths for the reference height. */
public enum class ElevationScaling {
    /** One factor R/(R + h₀), R = √(M·N): the usual grid-to-ground combined factor (a similarity in plan). */
    GAUSSIAN_MEAN_RADIUS,
    /** N/(N + h₀) east-west and M/(M + h₀) north-south: exact to first order at the reference (affine in plan). */
    ANISOTROPIC,
}

/** Point-by-point comparison of [GridLocalApproximation] with the exact map over a set of grid points. */
public class ExtentDistortionReport internal constructor(
    /** Largest horizontal distance of a sample from the reference, metres (grid). */
    public val maxRadiusM: Double,
    public val sampleCount: Int,
    public val maxHorizontalErrorM: Double,
    public val rmsHorizontalErrorM: Double,
    public val maxVerticalErrorM: Double,
    /** max − min point scale over the samples, parts per million. */
    public val pointScaleRangePpm: Double,
    /** max − min meridian convergence over the samples, degrees. */
    public val convergenceRangeDeg: Double,
    /** max − min elevation factor over the samples, parts per million (from the height range). */
    public val elevationFactorRangePpm: Double,
    /** d²/2R at [maxRadiusM] with R the Gaussian mean radius: the expected tangent-plane (curvature) drop. */
    public val curvatureDropEstimateM: Double,
    /** Largest 3D error of any one sample, metres (sampled maximum, not a bound over the region). */
    public val maxErrorM: Double,
    /** Grid point (E, N, h) of the largest 3D error. */
    public val worstPoint: Vector3,
) {
    /**
     * True when one affine placement reproduces every SAMPLE to within [toleranceM] (3D). This is a sampled check, not a
     * guaranteed bound over the region: the error between samples can be larger. The error field is smooth and close to
     * quadratic in position, so on a lattice that includes the corners the underestimate is small
     * (ExtentDistortionTest found no underestimate against a 41 × 41 lattice: the maximum was at a corner), but callers needing a guarantee should add margin.
     */
    public fun sampledMaxErrorWithin(toleranceM: Double): Boolean {
        require(toleranceM.isFinite() && toleranceM > 0) { "Tolerance must be positive" }
        return maxErrorM <= toleranceM
    }

    override fun toString(): String = "ExtentDistortionReport(r=${maxRadiusM}m, n=$sampleCount, h=${maxHorizontalErrorM}m, v=${maxVerticalErrorM}m, " +
        "scale range=${pointScaleRangePpm}ppm, convergence range=${convergenceRangeDeg}°)"
}

public object ExtentDistortion {
    /** Compare at [gridPoints] (E, N, ellipsoidal h). */
    public fun analyse(approximation: GridLocalApproximation, gridPoints: List<Vector3>): ExtentDistortionReport {
        require(gridPoints.isNotEmpty()) { "No sample points" }
        var maxH = 0.0; var sumH2 = 0.0; var maxV = 0.0; var maxR = 0.0; var worst = 0.0; var worstP = gridPoints[0]
        var kMin = Double.MAX_VALUE; var kMax = -Double.MAX_VALUE; var gMin = Double.MAX_VALUE; var gMax = -Double.MAX_VALUE
        var hMin = Double.MAX_VALUE; var hMax = -Double.MAX_VALUE
        val a = approximation
        for (p in gridPoints) {
            val e = a.error(p.x, p.y, p.z)
            val h = hypot(e.x, e.y); val v = kotlin.math.abs(e.z); val d3 = e.norm
            maxH = maxOf(maxH, h); sumH2 += h * h; maxV = maxOf(maxV, v)
            if (d3 > worst) { worst = d3; worstP = p }
            maxR = maxOf(maxR, hypot(p.x - a.referenceEastM, p.y - a.referenceNorthM))
            val (lat, lon) = ProjectionMethod.inverse(a.projection, p.x, p.y)!!
            val d = ProjectionDistortion.at(a.projection, lat, lon, a.ellipsoid)
            kMin = minOf(kMin, d.pointScale); kMax = maxOf(kMax, d.pointScale)
            gMin = minOf(gMin, d.convergenceDeg); gMax = maxOf(gMax, d.convergenceDeg)
            hMin = minOf(hMin, p.z); hMax = maxOf(hMax, p.z)
        }
        val lat = a.reference.latDeg
        val r = sqrt(a.ellipsoid.meridianRadiusM(lat) * a.ellipsoid.primeVerticalRadiusM(lat))
        val elevRange = (r / (r + hMin) - r / (r + hMax)) * 1e6
        return ExtentDistortionReport(maxR, gridPoints.size, maxH, sqrt(sumH2 / gridPoints.size), maxV, (kMax - kMin) * 1e6,
            gMax - gMin, elevRange, maxR * maxR / (2 * r), worst, worstP)
    }

    /**
     * Compare over a square of half-width [halfWidthM] about the reference, sampled on a [samplesPerSide]² lattice at
     * each of [heightOffsetsM] (relative to the reference height).
     */
    public fun analyseSquare(approximation: GridLocalApproximation, halfWidthM: Double, samplesPerSide: Int = 9,
                             heightOffsetsM: List<Double> = listOf(0.0)): ExtentDistortionReport {
        require(halfWidthM.isFinite() && halfWidthM > 0) { "Half-width must be positive" }
        require(samplesPerSide >= 2) { "At least two samples per side" }
        require(heightOffsetsM.isNotEmpty() && heightOffsetsM.all(Double::isFinite)) { "Height offsets must be finite" }
        val a = approximation
        val pts = ArrayList<Vector3>()
        for (i in 0 until samplesPerSide) for (j in 0 until samplesPerSide) for (dh in heightOffsetsM) {
            val u = -halfWidthM + 2 * halfWidthM * i / (samplesPerSide - 1); val v = -halfWidthM + 2 * halfWidthM * j / (samplesPerSide - 1)
            pts += Vector3(a.referenceEastM + u, a.referenceNorthM + v, a.referenceHeightM + dh)
        }
        return analyse(a, pts)
    }
}
