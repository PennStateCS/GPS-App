package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.transformTo
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid18Model
import io.github.pennstatecs.geokit.geoid.GeoidAvailability
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.SpcsProjection
import io.github.pennstatecs.geokit.projection.SpcsZones
import io.github.pennstatecs.geokit.projection.Utm
import io.github.pennstatecs.geokit.stats.RefCase
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * SurveyUncertainty against PROJ (pyproj 3.8.0 / PROJ 9.8.1; fixtures stats/projection_jacobians.txt and
 * stats/datum_jacobians.txt from tools/stats/gen_propagation_vectors.py) and against an analytic synthetic geoid.
 */
class SurveyUncertaintyReferenceTest {
    private val projections = StatsReferenceVectors.load("projection_jacobians.txt")
    private val datums = StatsReferenceVectors.load("datum_jacobians.txt")
    private val zero = CartesianCovariance(0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    private val sample = CartesianCovariance(4e-4, 9e-4, 2.5e-3, 1e-4, -2e-4, 3e-4)

    private fun pos(c: RefCase) = GeodeticPosition(c.scalar("lat"), c.scalar("lon"), c.scalar("h"))
    private fun ellipsoid(c: RefCase) = if (c.scalar("ellipsoid") == 1.0) Ellipsoid.WGS84 else Ellipsoid.GRS80
    private fun projection(c: RefCase): SpcsProjection {
        val zone = c.scalar("zone").toInt()
        return when (c.scalar("hemisphere")) {
            1.0 -> Utm.projection(zone, 'N')
            -1.0 -> Utm.projection(zone, 'S')
            else -> requireNotNull(SpcsZones.byEpsg(zone)).projection
        }
    }

    private fun projectionJacobian(c: RefCase, step: Double): DoubleArray {
        val p = projection(c)
        return SurveyUncertainty.jacobian(pos(c), ellipsoid(c), step) { q ->
            val (e, n) = p.forward(q.latDeg, q.lonDeg); doubleArrayOf(e, n, q.heightM)
        }
    }

    /** J C Jᵀ computed directly, for comparing whole propagated covariances. */
    private fun propagate(j: DoubleArray, c: CartesianCovariance): DoubleArray {
        val m = c.matrix()
        return DoubleArray(9) { idx ->
            val r = idx / 3; val s = idx % 3
            (0..2).sumOf { k -> (0..2).sumOf { l -> j[3 * r + k] * m[3 * k + l] * j[3 * s + l] } }
        }
    }

    @Test fun `UTM and SPCS derivatives match PROJ for every step size`() {
        for (c in projections.cases) {
            val ref = c.d("jacobian")
            for (step in listOf(0.01, 0.5, 10.0)) {
                // PROJ / GeoKit output noise ~1e-9 m over 2·step; truncation (step/R)² ≪ 1e-9.
                val tol = 3e-9 / step + 2e-9
                projectionJacobian(c, step).forEachIndexed { i, v -> close("$c step=$step J[$i]", ref[i], v, 0.0, tol) }
            }
        }
    }

    @Test fun `projected covariance is J C Jᵀ with the grid scale and convergence of PROJ`() {
        for (c in projections.cases) {
            val got = SurveyUncertainty.projected(pos(c), ellipsoid(c), projection(c), sample).matrix()
            val want = propagate(c.d("jacobian"), sample)
            val cs = maxOf(want[0], want[4], want[8])
            for (i in 0..8) close("$c C[$i]", want[i], got[i], 0.0, 2e-8 * cs)   // J agrees to ~1e-8 at a 0.5 m step
            if (c.scalar("h") != 0.0) continue
            val j = projectionJacobian(c, 0.5)
            val scale = sqrt(abs(j[0] * j[4] - j[1] * j[3]))                     // conformal: k² = det
            close("$c point scale", c.scalar("scale_h0"), scale, 0.0, 1e-8)
            val trueNorthGridBearing = Math.toDegrees(atan2(j[1], j[4]))
            close("$c convergence", -c.scalar("convergence_deg"), trueNorthGridBearing, 0.0, 1e-6)
        }
    }

    @Test fun `a projection that switches hemisphere or zone across the step is rejected, not differentiated`() {
        // Utm.forward picks hemisphere and zone per point: 10 000 km / zone jumps inside ±0.5 m.
        val nearEquator = GeodeticPosition(1e-7, -75.0, 0.0)
        assertThrows(IllegalArgumentException::class.java) {
            SurveyUncertainty.jacobian(nearEquator, Ellipsoid.WGS84, 0.5) { q -> Utm.forward(q.latDeg, q.lonDeg).let { doubleArrayOf(it.eastingM, it.northingM, q.heightM) } }
        }
        val zoneEdge = GeodeticPosition(41.0, -78.0 + 1e-7, 0.0)
        assertThrows(IllegalArgumentException::class.java) {
            SurveyUncertainty.jacobian(zoneEdge, Ellipsoid.WGS84, 0.5) { q -> Utm.forward(q.latDeg, q.lonDeg).let { doubleArrayOf(it.eastingM, it.northingM, q.heightM) } }
        }
        // A fixed projection over the same points is smooth and accepted.
        SurveyUncertainty.projected(nearEquator, Ellipsoid.WGS84, Utm.projection(18, 'N'), sample)
        SurveyUncertainty.projected(zoneEdge, Ellipsoid.WGS84, Utm.projection(18, 'N'), sample)
        // A raw longitude that wraps at ±180° is a jump, not a derivative.
        val antimeridian = GeodeticPosition(51.0, 180.0 - 1e-9, 0.0)
        assertThrows(IllegalArgumentException::class.java) {
            SurveyUncertainty.jacobian(antimeridian, Ellipsoid.WGS84, 0.5) { q -> doubleArrayOf(q.lonDeg * 1e5, q.latDeg * 1e5, q.heightM) }
        }
    }

    @Test fun `out-of-domain positions and perturbations fail`() {
        for (bad in listOf(GeodeticPosition(91.0, 0.0, 0.0), GeodeticPosition(0.0, 181.0, 0.0), GeodeticPosition(0.0, 0.0, Double.NaN)))
            assertThrows(IllegalArgumentException::class.java) { SurveyUncertainty.projected(bad, Ellipsoid.WGS84, Utm.projection(31, 'N'), sample) }
        for (step in listOf(0.0, 1e-4, 101.0, Double.NaN))
            assertThrows("$step", IllegalArgumentException::class.java) { SurveyUncertainty.projected(GeodeticPosition(41.0, -75.0, 0.0), Ellipsoid.WGS84, Utm.projection(18, 'N'), sample, step) }
        // An operation that has no finite value at a perturbed point (LCC at the opposite pole) is rejected.
        val lcc = requireNotNull(SpcsZones.byEpsg(6562)).projection
        assertThrows(IllegalArgumentException::class.java) { SurveyUncertainty.projected(GeodeticPosition(-90.0, -77.0, 0.0), Ellipsoid.GRS80, lcc, sample) }
    }

    private fun datumPair(c: RefCase): Pair<GeodeticDatum, GeodeticDatum> =
        if (c.name.startsWith("itrf2014_nad83")) GeodeticDatum.WGS84_ITRF2014 to GeodeticDatum.NAD83_2011
        else GeodeticDatum.WGS84_ITRF2014 to GeodeticDatum.ITRF2020

    /** The same operation `datum()` differentiates: transform, then ENU at the output point on the target ellipsoid. */
    private fun datumJacobian(c: RefCase, step: Double): DoubleArray {
        val (s, t) = datumPair(c); val epoch = CoordinateEpoch(c.scalar("epoch")); val p = pos(c)
        val out = s.transformTo(t, p, epoch)
        val enu = LocalEnu(out.latDeg, out.lonDeg, out.heightM, t.frame.ellipsoid)
        return SurveyUncertainty.jacobian(p, s.frame.ellipsoid, step) { q -> s.transformTo(t, q, epoch).let { enu.toEnu(it.latDeg, it.lonDeg, it.heightM) } }
    }

    @Test fun `ITRF2014 to NAD83(2011) and ITRF2020 Jacobians match PROJ at three epochs`() {
        for (c in datums.cases) {
            val (s, t) = datumPair(c)
            val out = s.transformTo(t, pos(c), CoordinateEpoch(c.scalar("epoch")))
            close("$c out lat", c.scalar("out_lat"), out.latDeg, 0.0, 1e-8)
            close("$c out lon", c.scalar("out_lon"), out.lonDeg, 0.0, 1e-8)
            val ref = c.d("jacobian")
            // Off-diagonals are ~1e-7 (frame rotation + ENU frame change over the shift); 5e-9 resolves them.
            for (step in listOf(0.1, 0.5, 5.0)) datumJacobian(c, step).forEachIndexed { i, v -> close("$c step=$step J[$i]", ref[i], v, 0.0, 3e-9 + 4e-9 / step) }
        }
    }

    @Test fun `datum covariance is J C Jᵀ plus the explicit model covariance`() {
        val model = CartesianCovariance(1e-4, 1e-4, 4e-4, 0.0, 0.0, 0.0)
        for (c in datums.cases.filter { it.scalar("epoch") == 2026.5 }) {
            val (s, t) = datumPair(c)
            val got = SurveyUncertainty.datum(s, t, pos(c), 2026.5, sample, model).matrix()
            val want = propagate(c.d("jacobian"), sample).also { it[0] += 1e-4; it[4] += 1e-4; it[8] += 4e-4 }
            val cs = maxOf(want[0], want[4], want[8])
            for (i in 0..8) close("$c C[$i]", want[i], got[i], 0.0, 2e-8 * cs)
        }
        // Identity: the propagated part is the input; the model term is still added (never assumed zero).
        val p = GeodeticPosition(41.0, -76.0, 100.0)
        val d = GeodeticDatum.NAD83_2011
        val id = SurveyUncertainty.datum(d, d, p, 2026.0, sample, zero).matrix()
        // The identity is still differentiated numerically (ENU round trip): ~1e-9 relative.
        sample.matrix().forEachIndexed { i, v -> close("identity[$i]", v, id[i], 0.0, 1e-8 * sample.zz) }
        close("identity + model", sample.zz + 4e-4, SurveyUncertainty.datum(d, d, p, 2026.0, sample, model).zz, 0.0, 1e-8 * sample.zz)
    }

    @Test fun `epoch changes the transformation but the Jacobian stays a near rotation`() {
        val a = datumJacobian(datums.case("itrf2014_nad83_2010.0_0"), 0.5)
        val b = datumJacobian(datums.case("itrf2014_nad83_2035.0_0"), 0.5)
        // Rows stay unit length to the Helmert scale (≤ 1e-8) at both epochs.
        for (j in listOf(a, b)) for (r in 0..2) close("row $r", 1.0, sqrt((0..2).sumOf { j[3 * r + it] * j[3 * r + it] }), 0.0, 2e-8)
    }

    // ------------------------------------------------------------------------------------------------- geoid

    /** Analytic synthetic geoid: N = 30 + gLat·(φ − 41°) + gLon·(λ + 76°) metres, optionally limited / relabelled. */
    private class LinearGeoid(
        private val gLat: Double, private val gLon: Double,
        private val maxLat: Double = 90.0, private val labelEastOf: Double? = null, private val stepAtLat: Double? = null,
        epoch: Double? = null,
    ) : GeoidModel {
        private val base = Geoid18Model(Geoid18Grid::fromClasspath)
        override val info: GeoidModelInfo = base.info.copy(referenceEpoch = epoch)
        override val availability: GeoidAvailability get() = GeoidAvailability.AVAILABLE
        override fun covers(latDeg: Double, lonDeg: Double): Boolean = latDeg <= maxLat
        override fun verticalDatumName(latDeg: Double, lonDeg: Double): String =
            if (labelEastOf != null && lonDeg > labelEastOf) "OTHER" else "NAVD88"
        override fun undulation(latDeg: Double, lonDeg: Double): GeoidResult =
            if (latDeg > maxLat) GeoidResult.Unavailable(GeoidUnavailableReason.OUTSIDE_COVERAGE, info.id, "synthetic edge")
            else GeoidResult.Value(30.0 + gLat * (latDeg - 41.0) + gLon * (lonDeg + 76.0) +
                (if (stepAtLat != null && latDeg > stepAtLat) 0.01 else 0.0), info.id, verticalDatumName(latDeg, lonDeg))
    }

    /** WGS84 meridian / prime-vertical radii, closed form (independent of GeoKit). */
    private fun radii(latDeg: Double): Pair<Double, Double> {
        val a = 6378137.0; val f = 1 / 298.257223563; val e2 = f * (2 - f)
        val s = sin(Math.toRadians(latDeg)); val w = sqrt(1 - e2 * s * s)
        return a * (1 - e2) / (w * w * w) to a / w
    }

    @Test fun `orthometric height propagation matches the analytic geoid gradient`() {
        val gLat = 0.8; val gLon = -0.5           // metres per degree
        val p = GeodeticPosition(41.2, -75.7, 300.0)
        val (m, n) = radii(p.latDeg)
        val dNdNorth = gLat / Math.toRadians(1.0) / (m + p.heightM)
        val dNdEast = gLon / Math.toRadians(1.0) / ((n + p.heightM) * cos(Math.toRadians(p.latDeg)))
        val j = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, -dNdEast, -dNdNorth, 1.0)
        val sigma = 0.02
        for (step in listOf(0.1, 0.5, 20.0)) {
            val got = SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(gLat, gLon), sample, sigma, step)!!.matrix()
            val want = propagate(j, sample).also { it[8] += sigma * sigma }
            // Linear in (φ, λ), not in local metres: truncation (step/R)² plus ENU roundoff ~1e-9 m / step.
            val cs = maxOf(want[0], want[4], want[8])
            for (i in 0..8) close("step=$step C[$i]", want[i], got[i], 0.0, (2e-8 + 2e-9 / step) * cs)
        }
        // The horizontal-gradient contribution is visible: a pure horizontal error moves H.
        val hz = CartesianCovariance(1.0, 1.0, 0.0, 0.0, 0.0, 0.0)
        val h = SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(gLat, gLon), hz, 0.0)!!
        close("gradient term", dNdEast * dNdEast + dNdNorth * dNdNorth, h.zz, 1e-7)
    }

    @Test fun `missing data, boundaries and relabelled datums give null, jumps and time-dependent models fail`() {
        val p = GeodeticPosition(41.0, -76.0, 100.0)
        assertNull("no value at the position", SurveyUncertainty.orthometric(GeodeticPosition(41.5, -76.0, 0.0), Ellipsoid.WGS84, LinearGeoid(0.8, -0.5, maxLat = 41.2), sample, 0.02))
        assertNull("a perturbation leaves the model", SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(0.8, -0.5, maxLat = 41.0 + 1e-7), sample, 0.02))
        assertNull("a perturbation changes the vertical datum", SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(0.8, -0.5, labelEastOf = -76.0 + 1e-7), sample, 0.02))
        assertThrows("1 cm jump inside the step", IllegalArgumentException::class.java) {
            SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(0.8, -0.5, stepAtLat = 41.0 + 1e-7), sample, 0.02)
        }
        assertThrows("time-dependent model", IllegalArgumentException::class.java) {
            SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(0.8, -0.5, epoch = 2020.0), sample, 0.02)
        }
        for (s in listOf(-0.01, Double.NaN)) assertThrows(IllegalArgumentException::class.java) { SurveyUncertainty.orthometric(p, Ellipsoid.WGS84, LinearGeoid(0.8, -0.5), sample, s) }
    }

    @Test fun `GEOID18 propagation is stable across step sizes and outside coverage is null`() {
        val geoid = Geoid18Model(Geoid18Grid::fromClasspath)
        val p = GeodeticPosition(40.79, -77.86, 350.0)
        val results = listOf(0.05, 0.5, 5.0).map { SurveyUncertainty.orthometric(p, Ellipsoid.GRS80, geoid, sample, 0.015, it)!! }
        for (r in results) close("H variance vs 0.5 m step", results[1].zz, r.zz, 0.0, 1e-9)
        // GEOID18 gradients are ~1e-4 m/m: the horizontal contribution is tiny next to σh² + σmodel².
        assertTrue(abs(results[1].zz - (sample.zz + 0.015 * 0.015)) < 1e-5)
        assertNull("outside GEOID18", SurveyUncertainty.orthometric(GeodeticPosition(51.5, -0.1, 0.0), Ellipsoid.GRS80, geoid, sample, 0.015))
        assertNotNull("Puerto Rico (PRVD02)", SurveyUncertainty.orthometric(GeodeticPosition(18.2, -66.5, 50.0), Ellipsoid.GRS80, geoid, sample, 0.015))
    }
}
