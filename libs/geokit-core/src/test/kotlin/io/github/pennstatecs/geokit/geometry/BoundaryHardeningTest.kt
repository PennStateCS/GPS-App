package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.projection.GridGroundScale
import io.github.pennstatecs.geokit.projection.ProjectionDistortion
import io.github.pennstatecs.geokit.projection.Utm
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.stats.RobustStatistics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.random.Random

class BoundaryHardeningTest {
    private val r = Random(8)

    @Test fun poseAveragingIsInvariantToCommonWeightFactors() {
        val rots = List(10) { Rotation3.fromAxisAngle(Vector3(r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0), 1.0), r.nextDouble(0.0, 0.3)) }
        val w = DoubleArray(10) { 1.0 + it }
        val base = PoseAveraging.rotationSpread(rots, w)
        for (k in doubleArrayOf(1e-300, 1e-100, 1e100, 1e300 / 10)) {
            val s = PoseAveraging.rotationSpread(rots, DoubleArray(10) { w[it] * k })
            assertTrue("k=$k", s.meanRotation.isClose(base.meanRotation, 1e-14))
            assertEquals(base.rmsAngleRad, s.rmsAngleRad, 1e-14)
            assertEquals(base.eigenGap, s.eigenGap, 1e-12)
        }
        // Near-tie: two rotations ~180° apart with almost equal weights give a small but nonzero gap.
        val near = PoseAveraging.rotationSpread(listOf(Rotation3.IDENTITY, Rotation3.about(Axis.X, PI)), doubleArrayOf(1.0, 1.0 + 1e-6))
        assertTrue(near.eigenGap in 1e-8..1e-6)
        // Huge translations do not overflow the RMS.
        val far = PoseAveraging.poseSpread(listOf(RigidTransform3(Rotation3.IDENTITY, Vector3(1e200, 0.0, 0.0)),
            RigidTransform3(Rotation3.IDENTITY, Vector3(-1e200, 0.0, 0.0))))
        assertEquals(1e200, far.rmsTranslation!!, 1e186)
    }

    @Test fun summaryStatisticsAtExtremeMagnitudes() {
        assertEquals(1e200 * kotlin.math.sqrt(2.5), RobustStatistics.rms(doubleArrayOf(1e200, -2e200)), 1e186)
        assertEquals(1e-200 * kotlin.math.sqrt(2.5), RobustStatistics.rms(doubleArrayOf(1e-200, -2e-200)), 1e-214)
        assertEquals(0.0, RobustStatistics.rms(DoubleArray(3)), 0.0)
        // Interpolating between −MAX and +MAX must not overflow to infinity.
        val q = RobustStatistics.quantile(doubleArrayOf(-Double.MAX_VALUE, Double.MAX_VALUE), 0.5)
        assertTrue(q.isFinite()); assertEquals(0.0, q, 1e292)
        assertThrows(IllegalArgumentException::class.java) { RobustStatistics.mad(doubleArrayOf(-Double.MAX_VALUE, -Double.MAX_VALUE, Double.MAX_VALUE)) }
    }

    @Test fun planeFitAtVeryLargeOffsets() {
        val origin = Vector3(3e7, -2e7, 5e6)
        val pts = List(100) { origin + Vector3(r.nextDouble(-5.0, 5.0), r.nextDouble(-5.0, 5.0), 0.0) }
        val fit = GeometricFit.plane(pts)
        assertEquals(1.0, kotlin.math.abs(fit.plane.normal dot Vector3.Z), 1e-12)
        assertTrue(fit.maxDistance < 1e-8)
        // Points that are coincident to rounding are rejected rather than given an arbitrary direction.
        assertThrows(IllegalArgumentException::class.java) { GeometricFit.line(List(5) { origin }) }
    }

    @Test fun projectionValidityChecks() {
        val z18 = Utm.projection(18, 'N')
        val ok = ProjectionDistortion.at(z18, 40.0, -75.5, Ellipsoid.WGS84)
        assertTrue(ok.isConformal()); assertTrue(ok.pointScale > 0)
        // Far outside the zone (60° from the central meridian) TM is still conformal but heavily distorted: the
        // self-check passes, which is why zone validity is a separate question for the caller.
        val far = ProjectionDistortion.at(z18, 10.0, -15.0, Ellipsoid.WGS84)
        assertTrue(far.pointScale > 1.4)
        assertThrows(IllegalArgumentException::class.java) { ProjectionDistortion.at(z18, 89.95, -75.0) }
        assertThrows(IllegalArgumentException::class.java) { ProjectionDistortion.at(z18, Double.NaN, -75.0) }
    }

    @Test fun gridGroundInputs() {
        val s = GridGroundScale(0.9996, 250.0, 41.0)
        assertThrows(IllegalArgumentException::class.java) { s.groundDistance(Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { s.toGround(0.0, 0.0, Double.POSITIVE_INFINITY, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { GridGroundScale(-1.0, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { GridGroundScale(1.0, -20_000.0, 0.0) }
        assertFalse(s.combinedFactor.isNaN())
    }
}
