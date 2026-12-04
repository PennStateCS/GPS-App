package io.github.pennstatecs.geokit

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.geometry.RobustGeometricFit
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.projection.ElevationScaling
import io.github.pennstatecs.geokit.projection.ExtentDistortion
import io.github.pennstatecs.geokit.projection.GridLocalApproximation
import io.github.pennstatecs.geokit.projection.SpcsZones
import io.github.pennstatecs.geokit.stats.CorrelatedTrend
import io.github.pennstatecs.geokit.stats.DeterministicRandom
import io.github.pennstatecs.geokit.stats.RansacOptions
import io.github.pennstatecs.geokit.stats.SerialCorrelation
import io.github.pennstatecs.geokit.survey.Fresnel
import io.github.pennstatecs.geokit.survey.HorizontalElement
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

/**
 * Numerical regression suite for the Phase 3–6 core capabilities.
 *
 * Two kinds of expected value, kept apart:
 * - REFERENCE: computed independently of this library (mpmath at 30 digits, while preparing this test; the script is
 *   not part of the build). Tolerances reflect the documented accuracy.
 * - SNAPSHOT: this implementation's own output when the test was written (commit after c8e4a20). They are not claims of
 *   truth; they make any change in results visible, with tolerances near double rounding so that only deliberate
 *   changes fail. Update a snapshot only together with the reason for the change.
 */
class NumericalRegressionTest {
    @Test fun `reference - clothoid end point by 30-digit quadrature`() {
        // Entry spiral L = 60, R = 300 from (100, 0) bearing 90°: E = 100 + ∫cos(s²/2RL), N = ∫sin(s²/2RL) over 0..60.
        val e = HorizontalElement.Spiral.entry(100.0, 0.0, 90.0, 60.0, 300.0, turnsLeft = true).end
        assertEquals(159.940027771368396638931235945, e.eastM, 1e-12)
        assertEquals(1.99857188303752673917587383137, e.northM, 1e-12)
        assertEquals(90 - Math.toDegrees(0.1), e.bearingDeg, 1e-12)   // deflection L/2R = 0.1 rad
    }

    @Test fun `reference - Fresnel integrals at 3_7 by 30-digit mpmath`() {
        val (c, s) = Fresnel.cs(3.7)
        assertEquals(0.541945662154487569889338842245, c, 2e-15)
        assertEquals(0.574980349887472823452315240057, s, 2e-15)
    }

    @Test fun `snapshot - deterministic random stream and RANSAC`() {
        val r = DeterministicRandom(1)
        assertEquals(-7995527694508729151L, r.nextLong()); assertEquals(-4689498862643123097L, r.nextLong()); assertEquals(295, r.nextInt(1000))
        val pts = List(40) { i -> val q = DeterministicRandom(i.toLong()); Vector3(q.nextDouble() * 10, q.nextDouble() * 10, if (i % 5 == 0) 3.0 + q.nextDouble() else 0.01 * q.nextDouble()) }
        val f = RobustGeometricFit.plane(pts, RansacOptions(0.02, seed = 4))
        assertEquals(9880, f.iterations)   // C(40, 3) ≤ maxIterations: exhaustive
        assertEquals(32, f.inlierCount)
        assertEquals(0.9999999301462277, f.model!!.plane.normal.z, 1e-14)
        assertEquals(0.003437042064460059, f.cost, 1e-16)
    }

    @Test fun `snapshot - extent distortion of a 1 km site in PA North`() {
        val pa = SpcsZones.byEpsg(6562)!!; val (x, y) = pa.projection.forward(40.80, -77.86)
        val r = ExtentDistortion.analyseSquare(GridLocalApproximation(pa.projection, x, y, 330.0, Ellipsoid.GRS80, ElevationScaling.GAUSSIAN_MEAN_RADIUS), 1000.0)
        assertEquals(0.001797853868750768, r.maxHorizontalErrorM, 1e-12)
        // Vertical: dominated by the Earth-curvature drop d²/2R at the corner (√2 km): 0.157 m.
        assertEquals(0.15686820896269182, r.maxVerticalErrorM, 1e-10)
        assertEquals(3.362676755935823, r.pointScaleRangePpm, 1e-8)
    }

    @Test fun `snapshot - correlated trend and autocorrelation time`() {
        val t = DoubleArray(50) { it.toDouble() }; val y = DoubleArray(50) { 0.1 * it + sin(it * 0.7) }
        val f = CorrelatedTrend.fit(t, y, replicates = 99, seed = 2)
        assertEquals(0.10024535469479037, f.slope, 1e-15)
        assertEquals(0.007004081296416207, f.naiveStandardError, 1e-15)
        assertEquals(0.010031426920449879, f.neweyWestStandardError, 1e-15)
        assertEquals(0.08240534801363725, f.bootstrapLower, 1e-14); assertEquals(0.12211863377583779, f.bootstrapUpper, 1e-14)
        assertEquals(13.172060686998252, SerialCorrelation.integratedAutocorrelationTime(y)!!, 1e-12)
    }
}
