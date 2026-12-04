package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SimilarityCalibrationTest {
    private val cases = CalibrationReferenceVectors.load("similarity.txt")

    @Test fun matchesWeightedSvdForSiteCoordinatesNoisyAndPlanarNetworks() {
        for (case in cases) {
            val fit = SimilarityCalibration.fit(case.controls(), 0.99, 1.01)
            val t = fit.transform
            // Coordinates near ECEF magnitudes have nm quantisation. Scale and orientation are
            // compared to an SVD of the same stored doubles and do not depend on the site offset.
            val metreTolerance = maxOf(5e-10, 16 * Math.ulp(case.magnitude))
            assertEquals(case.name, case.scalar("scale"), t.scale, 5e-12 * t.scale)
            assertArrayEquals(case.name, case.d("rotation"), t.rotation(), 1e-12)
            assertArrayEquals(case.name, case.d("translation"), components(t.translation), metreTolerance)
            assertEquals(case.name, case.scalar("rms"), fit.fitResiduals.spatialRmsM, metreTolerance)
            assertEquals(case.name, case.scalar("maximum"), fit.fitResiduals.maxSpatialM, metreTolerance)
            assertEquals(case.name, t.scale !in 0.99..1.01, fit.scaleOutsideRange)
            for (p in case.controls()) {
                val back = t.inverse(t.apply(p.source))
                assertArrayEquals(case.name, components(p.source), components(back), metreTolerance)
            }
        }
    }

    @Test fun deterministicRandomRotationsIncludingNearHalfTurnsAndIndependentChecks() {
        val rng = Random(471)
        repeat(80) { i ->
            val axis = DoubleArray(3) { rng.nextDouble(-1.0, 1.0) }
            val norm = kotlin.math.sqrt(axis.sumOf { it * it })
            for (j in axis.indices) axis[j] /= norm
            val angle = if (i % 5 == 0) Math.PI - 1e-9 else rng.nextDouble(-Math.PI, Math.PI)
            val c = kotlin.math.cos(angle)
            val s = kotlin.math.sin(angle)
            val scale = rng.nextDouble(0.2, 5.0)
            // Rodrigues' vector formula is independent of the solver's quaternion representation.
            fun observe(id: Int): ControlPoint {
                val x = DoubleArray(3) { rng.nextDouble(-100.0, 100.0) }
                val dot = x.indices.sumOf { axis[it] * x[it] }
                val y = DoubleArray(3) { j ->
                    val k = (j+1)%3
                    val l = (j+2)%3
                    scale * (c*x[j] + s*(axis[k]*x[l] - axis[l]*x[k]) + (1-c)*axis[j]*dot) + 7.0*j
                }
                return ControlPoint("p$id", point(x), point(y), rng.nextDouble(0.1, 10.0))
            }
            val controls = List(8, ::observe)
            val fit = SimilarityCalibration.fit(controls.take(7), .99, 1.01)
            assertEquals(scale, fit.transform.scale, 1e-12)
            val check = SimilarityCalibration.evaluate(fit.transform, controls.takeLast(1))
            assertTrue(check.maxSpatialM < 1e-10)
            assertEquals(listOf("p7"), check.residuals.map { it.id })
        }
    }

    @Test fun mirroredVolumeIsRejectedButPlanarHandednessIsReported() {
        val pts = cases.first().controls().map { p ->
            ControlPoint(p.id, p.source, CalibrationPoint(-p.source.eastM, p.source.northM, p.source.upM), p.weight)
        }
        assertThrows(InsufficientControlGeometryException::class.java) { SimilarityCalibration.fit(pts, .9, 1.1) }
        assertFalse(SimilarityCalibration.fit(cases.single { it.name == "planar" }.controls(), .1, 3.0).handednessResolved)
        assertTrue(SimilarityCalibration.fit(cases.first().controls(), .1, 3.0).handednessResolved)
    }

    @Test fun rejectsInvalidScalePolicyIdsAndInsufficientGeometry() {
        val pts = cases.first().controls()
        for ((lo,hi) in listOf(0.0 to 1.0, 1.0 to .9, Double.NaN to 2.0, .1 to Double.POSITIVE_INFINITY))
            assertThrows(IllegalArgumentException::class.java) { SimilarityCalibration.fit(pts, lo, hi) }
        assertThrows(IllegalArgumentException::class.java) { SimilarityCalibration.fit(pts + pts.first(), .1, 2.0) }
        assertThrows(InsufficientControlGeometryException::class.java) { SimilarityCalibration.fit(pts.take(2), .1, 2.0) }
        val line = (0..4).map { val p = CalibrationPoint(it.toDouble(), 0.0, 0.0); ControlPoint("p$it", p, p) }
        assertThrows(InsufficientControlGeometryException::class.java) { SimilarityCalibration.fit(line, .1, 2.0) }
    }

    @Test fun scaleRemainsExplicitAndFitWeightsAreRelative() {
        val pts = cases.single { it.name == "feet_conversion" }.controls()
        assertTrue(RigidCalibration.fit(pts).fitResiduals.spatialRmsM > 1.0)
        val fit = SimilarityCalibration.fit(pts, .9, 1.1)
        assertTrue(fit.scaleOutsideRange)
        val scaled = pts.map { ControlPoint(it.id, it.source, it.target, it.weight * 1e-200) }
        assertTrue(abs(fit.transform.scale - SimilarityCalibration.fit(scaled, .9, 1.1).transform.scale) < 1e-14)
    }

    private fun components(p: CalibrationPoint) = doubleArrayOf(p.eastM, p.northM, p.upM)
    private fun point(v: DoubleArray) = CalibrationPoint(v[0], v[1], v[2])
}
