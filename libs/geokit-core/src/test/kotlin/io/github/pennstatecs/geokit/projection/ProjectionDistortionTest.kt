package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class ProjectionDistortionTest {
    private val wgs = Ellipsoid.WGS84

    /** Snyder (1987) eq. 8-11 and 8-13 series for TM point scale and convergence; truncation ~A⁶ ≈ 1e-11 at Δλ = 1°. */
    private fun tmSeries(latDeg: Double, dLonDeg: Double, k0: Double): Pair<Double, Double> {
        val phi = Math.toRadians(latDeg); val e2 = wgs.eccentricitySquared; val ep2 = e2 / (1 - e2)
        val a = Math.toRadians(dLonDeg) * cos(phi); val c = ep2 * cos(phi).pow(2); val t = tan(phi).pow(2)
        val k = k0 * (1 + (1 + c) * a * a / 2 + (5 - 4 * t + 42 * c + 13 * c * c - 28 * ep2) * a.pow(4) / 24 +
            (61 - 148 * t + 16 * t * t) * a.pow(6) / 720)
        val l = Math.toRadians(dLonDeg)
        val gamma = l * sin(phi) * (1 + l * l * cos(phi).pow(2) * (1 + 3 * c + 2 * c * c) / 3 +
            l.pow(4) * cos(phi).pow(4) * (2 - t) / 15)
        return k to Math.toDegrees(gamma)
    }

    @Test fun utmMatchesSeriesAndIsExactOnTheCentralMeridian() {
        val zone18 = Utm.projection(18, 'N')   // central meridian −75°
        val cm = ProjectionDistortion.at(zone18, 40.8, -75.0, wgs)
        assertEquals(0.9996, cm.pointScale, 1e-10)
        assertEquals(0.0, cm.convergenceDeg, 1e-12)
        for (lat in listOf(5.0, 30.0, 40.8, 60.0)) for (dLon in listOf(-2.5, -1.0, 0.5, 1.0, 2.9)) {
            val d = ProjectionDistortion.at(zone18, lat, -75.0 + dLon, wgs)
            val (k, g) = tmSeries(lat, dLon, 0.9996)
            assertEquals("k $lat $dLon", k, d.pointScale, 2e-9)
            // The γ series omits ellipsoidal terms of order l⁵: tight within 1° of the CM, looser at the zone edge.
            assertEquals("γ $lat $dLon", g, d.convergenceDeg, if (kotlin.math.abs(dLon) <= 1.0) 1e-8 else 5e-8)
            assertTrue(d.conformalityError < 1e-8)
        }
        // East of the central meridian in the northern hemisphere, grid north is east of true north (γ > 0).
        assertTrue(ProjectionDistortion.at(zone18, 40.0, -74.0, wgs).convergenceDeg > 0)
        assertTrue(ProjectionDistortion.at(Utm.projection(18, 'S'), -40.0, -74.0, wgs).convergenceDeg < 0)
    }

    @Test fun lambertConvergenceIsLinearInLongitudeAndScaleIsOneOnStandardParallels() {
        // Pennsylvania North (NAD83) parameters: origin 40°10′, CM −77°45′, standard parallels 40°53′ and 41°57′.
        val lcc = Lcc2(40 + 10.0 / 60, -77.75, 40 + 53.0 / 60, 41 + 57.0 / 60, 600_000.0, 0.0)
        for (sp in listOf(40 + 53.0 / 60, 41 + 57.0 / 60)) {
            assertEquals(1.0, ProjectionDistortion.at(lcc, sp, -76.0).pointScale, 2e-9)
        }
        val mid = ProjectionDistortion.at(lcc, 41.42, -77.75).pointScale
        assertTrue("between the parallels the scale is below 1: $mid", mid < 1.0 && mid > 0.99995)
        // γ = n·Δλ exactly for LCC, independent of latitude.
        val g1 = ProjectionDistortion.at(lcc, 40.3, -76.75).convergenceDeg
        val g2 = ProjectionDistortion.at(lcc, 42.1, -76.75).convergenceDeg
        val g3 = ProjectionDistortion.at(lcc, 41.0, -75.75).convergenceDeg
        assertEquals(g1, g2, 1e-8)
        assertEquals(2 * g1, g3, 1e-8)
        assertTrue(g1 > 0)
        assertEquals(0.0, ProjectionDistortion.at(lcc, 41.0, -77.75).convergenceDeg, 1e-10)
    }

    @Test fun gridGroundScale() {
        val s = GridGroundScale(pointScale = 0.9996, ellipsoidHeightM = 300.0, latDeg = 40.8)
        val r = sqrt(Ellipsoid.GRS80.meridianRadiusM(40.8) * Ellipsoid.GRS80.primeVerticalRadiusM(40.8))
        assertEquals(r / (r + 300.0), s.elevationFactor, 1e-15)
        assertEquals(0.9996 * r / (r + 300.0), s.combinedFactor, 1e-15)
        assertEquals(1000.0, s.gridDistance(s.groundDistance(1000.0)), 1e-12)
        assertTrue(s.groundDistance(1000.0) > 1000.0)  // grid shrinks at k < 1 and above the ellipsoid
        // Height sensitivity: about 1 ppm per 6.4 m.
        val dh = GridGroundScale(1.0, 6.37, 45.0).elevationFactor
        assertEquals(-1.0, (dh - 1) * 1e6, 0.01)
        val (ge, gn) = s.toGround(500_000.0, 4_500_000.0, 500_100.0, 4_500_050.0)
        val (be, bn) = s.toGrid(500_000.0, 4_500_000.0, ge, gn)
        assertEquals(500_100.0, be, 1e-9); assertEquals(4_500_050.0, bn, 1e-9)
        assertEquals(100.0 / s.combinedFactor, ge - 500_000.0, 1e-9)
        assertThrows(IllegalArgumentException::class.java) { GridGroundScale(0.0, 0.0, 0.0) }
        val viaProjection = GridGroundScale.at(Utm.projection(18, 'N'), 40.8, -75.0, 300.0, wgs)
        assertEquals(0.9996, viaProjection.pointScale, 1e-10)
    }
}
