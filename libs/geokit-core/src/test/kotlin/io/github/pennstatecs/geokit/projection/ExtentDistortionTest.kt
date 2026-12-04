package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class ExtentDistortionTest {
    private val zone = 18
    private val tm = Utm.projection(zone, 'N')
    private fun at(lat: Double, dLon: Double, h: Double, mode: ElevationScaling = ElevationScaling.GAUSSIAN_MEAN_RADIUS): GridLocalApproximation {
        val (e, n) = tm.forward(lat, Utm.centralMeridianDeg(zone) + dLon)
        return GridLocalApproximation(tm, e, n, h, Ellipsoid.WGS84, mode)
    }
    private val latitudes = listOf(0.5, 40.8, 60.0, 75.0)
    private val extents = listOf(10.0, 100.0, 1_000.0, 10_000.0, 50_000.0)

    @Test fun approximationAndExactAgreeAtTheReference() {
        val a = at(40.8, 1.0, 350.0)
        assertEquals(0.0, a.approximateEnu(a.referenceEastM, a.referenceNorthM, 350.0).norm, 0.0)
        assertTrue(a.exactEnu(a.referenceEastM, a.referenceNorthM, 350.0).norm < 1e-6)
        val p = Vector3(37.0, -12.0, 0.0)
        assertEquals(0.0, (a.localAffine().applyPoint(p) - a.approximateEnu(a.referenceEastM + 37.0, a.referenceNorthM - 12.0, 350.0)).norm, 1e-12)
    }

    @Test fun verticalErrorIsTheTangentPlaneCurvatureDrop() {
        for (lat in latitudes) for (d in extents.drop(1)) {
            val r = ExtentDistortion.analyseSquare(at(lat, 1.0, 300.0), d)
            assertEquals("lat $lat d $d", 1.0, r.maxVerticalErrorM / r.curvatureDropEstimateM, 0.01)
        }
    }

    @Test fun offMeridianHorizontalErrorIsDominatedByScaleVariation() {
        // Away from the TM central meridian point scale changes linearly with easting; the error of one factor over the
        // extent is a fixed fraction of (scale range × radius). Measured ratio ≈ 0.36 for a square sample lattice.
        for (lat in latitudes) for (d in listOf(1_000.0, 10_000.0)) {
            val r = ExtentDistortion.analyseSquare(at(lat, 2.5, 0.0), d)
            val ratio = r.maxHorizontalErrorM / (r.pointScaleRangePpm * 1e-6 * r.maxRadiusM)
            assertTrue("lat $lat d $d ratio $ratio", ratio in 0.25..0.5)
        }
    }

    @Test fun errorGrowsQuadraticallyOffMeridianAtZeroHeight() {
        for (lat in latitudes) {
            val e = listOf(100.0, 1_000.0).map { ExtentDistortion.analyseSquare(at(lat, 2.5, 0.0), it).maxHorizontalErrorM }
            assertEquals("lat $lat", 100.0, e[1] / e[0], 5.0)
        }
    }

    @Test fun gaussianElevationFactorLeavesALinearAnisotropyTermThatTheAnisotropicModeRemoves() {
        // On the central meridian at 300 m the one-factor approximation is wrong by ≈ h·(1/√(MN) − 1/N) per metre.
        for (lat in latitudes) {
            val g = ExtentDistortion.analyseSquare(at(lat, 0.0, 300.0), 100.0)
            val a = ExtentDistortion.analyseSquare(at(lat, 0.0, 300.0, ElevationScaling.ANISOTROPIC), 100.0)
            val m = Ellipsoid.WGS84.meridianRadiusM(lat); val n = Ellipsoid.WGS84.primeVerticalRadiusM(lat)
            val predicted = 300.0 * (1 / sqrt(m * n) - 1 / n) * 100.0 // along the axis of a 100 m half-width
            assertTrue("lat $lat: ${g.maxHorizontalErrorM} vs predicted $predicted", g.maxHorizontalErrorM >= 0.9 * predicted)
            assertTrue("lat $lat: anisotropic ${a.maxHorizontalErrorM}", a.maxHorizontalErrorM < 0.05 * g.maxHorizontalErrorM || a.maxHorizontalErrorM < 1e-7)
        }
    }

    @Test fun smallSitesNeedNoMoreThanOneTransformAndLargeOnesDo() {
        // 100 m site, 300 m height, 2.5° off the meridian at 40.8° N: < 1 mm horizontally.
        val small = ExtentDistortion.analyseSquare(at(40.8, 2.5, 300.0), 100.0)
        assertTrue(small.maxHorizontalErrorM < 1e-3)
        // Vertical curvature (1.6 mm at 141 m) already exceeds 1 mm in 3D: the plan says so rather than hiding it.
        assertFalse(small.sampledMaxErrorWithin(1e-3)); assertTrue(small.sampledMaxErrorWithin(5e-3))
        val large = ExtentDistortion.analyseSquare(at(40.8, 2.5, 300.0), 10_000.0)
        assertTrue(large.maxHorizontalErrorM > 0.1); assertFalse(large.sampledMaxErrorWithin(0.05))
    }

    @Test fun heightRangeIsReportedAsElevationFactorVariation() {
        val r = ExtentDistortion.analyseSquare(at(40.8, 1.0, 300.0), 1_000.0, heightOffsetsM = listOf(-100.0, 0.0, 100.0))
        // 200 m of height ≈ 31 ppm of elevation factor.
        assertEquals(31.4, r.elevationFactorRangePpm, 0.3)
        assertEquals(27, r.sampleCount / 9)
    }

    @Test fun lambertZonesBehaveTheSameWay() {
        val pa = Lcc2(40 + 10.0 / 60, -77.75, 40 + 53.0 / 60, 41 + 57.0 / 60, 600_000.0, 0.0)
        val (e, n) = pa.forward(41.0, -76.5)
        val a = GridLocalApproximation(pa, e, n, 300.0)
        val r = ExtentDistortion.analyseSquare(a, 1_000.0)
        assertEquals(1.0, r.maxVerticalErrorM / r.curvatureDropEstimateM, 0.01)
        assertTrue(r.maxHorizontalErrorM < 0.01)
    }

    @Test fun sampledMaximumUnderestimatesTheDenseMaximumOnlySlightly() {
        // Sampled vs dense: a 5 × 5 lattice (the placement plan's) against 41 × 41 over the same squares.
        var worstRatio = 0.0
        for (off in listOf(0.0, 1.5, 2.5)) for (hw in listOf(100.0, 1_000.0, 10_000.0)) {
            val a = at(40.8, off, 300.0)
            val sparse = ExtentDistortion.analyseSquare(a, hw, 5, listOf(-20.0, 20.0)).maxErrorM
            val dense = ExtentDistortion.analyseSquare(a, hw, 41, listOf(-20.0, 20.0)).maxErrorM
            assertTrue(dense >= sparse * (1 - 1e-12))
            worstRatio = maxOf(worstRatio, dense / sparse)
        }
        println("dense/sparse max-error ratio: $worstRatio")
        // The maximum lies at the corners of these squares, which both lattices contain.
        assertTrue("ratio $worstRatio", worstRatio < 1.05)
    }
}
