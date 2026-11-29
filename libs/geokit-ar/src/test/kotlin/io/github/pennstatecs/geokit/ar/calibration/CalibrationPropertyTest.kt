package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.angleDiffDeg
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Deterministic randomised properties (seeded java.util.Random), first over realistic survey ranges (≤ 1 km networks,
 * mm–dm noise, UTM / ECEF offsets), then stress cases. Tolerances scale with ulp(coordinate magnitude) and the network
 * spread, as justified in ControlPointCalibrationReferenceTest.
 */
class CalibrationPropertyTest {
    private val rnd = Random(20261132L)

    private fun network(n: Int, radius: Double, offset: Double, heading: Double, t: CalibrationPoint, noise: Double, weights: Boolean): List<ControlPoint> {
        val tr = HeadingTransform(heading, t)
        return List(n) { i ->
            val s = CalibrationPoint(offset + radius * (2 * rnd.nextDouble() - 1), offset * 0.9 + radius * (2 * rnd.nextDouble() - 1), radius * 0.05 * rnd.nextGaussian())
            val q = tr.apply(s)
            ControlPoint("p$i", s, CalibrationPoint(q.eastM + noise * rnd.nextGaussian(), q.northM + noise * rnd.nextGaussian(), q.upM + noise * rnd.nextGaussian()),
                if (weights) kotlin.math.exp(4 * rnd.nextDouble() - 2) else 1.0)
        }
    }

    private fun scenarios() = (0 until 40).map { k ->
        val offset = listOf(0.0, 4.5e5, 4.4e6, 1.1e6)[k % 4]
        network(3 + k % 7, listOf(5.0, 50.0, 800.0)[k % 3], offset, 360 * rnd.nextDouble() - 180,
            CalibrationPoint(100 * rnd.nextGaussian(), 100 * rnd.nextGaussian(), 5 * rnd.nextGaussian()), listOf(0.0, 0.002, 0.05)[k % 3], k % 2 == 0)
    }

    private fun magnitude(p: List<ControlPoint>) = p.maxOf { maxOf(abs(it.source.eastM), abs(it.source.northM), abs(it.target.eastM), abs(it.target.northM)) }

    @Test fun `apply then inverse recovers the point and distances are preserved`() {
        repeat(200) {
            val t = HeadingTransform(720 * rnd.nextDouble() - 360, CalibrationPoint(1e3 * rnd.nextGaussian(), 1e3 * rnd.nextGaussian(), 10 * rnd.nextGaussian()))
            val a = CalibrationPoint(4.4e6 * rnd.nextDouble(), 4.4e6 * rnd.nextDouble(), 100 * rnd.nextGaussian())
            val b = CalibrationPoint(a.eastM + 50 * rnd.nextGaussian(), a.northM + 50 * rnd.nextGaussian(), a.upM)
            val back = t.inverse(t.apply(a))
            val tol = 8 * Math.ulp(4.4e6)
            assertEquals(a.eastM, back.eastM, tol); assertEquals(a.northM, back.northM, tol); assertEquals(a.upM, back.upM, tol)
            val ta = t.apply(a); val tb = t.apply(b)
            assertEquals(kotlin.math.hypot(a.eastM - b.eastM, a.northM - b.northM), kotlin.math.hypot(ta.eastM - tb.eastM, ta.northM - tb.northM), 16 * Math.ulp(4.4e6))
        }
    }

    @Test fun `heading fits are invariant to common translations and weight scale, reorder-stable`() {
        for (p in scenarios()) {
            val base = ControlPointCalibration.fitHeading(p).transform
            val tol = Math.toDegrees(64 * Math.ulp(magnitude(p) + 1e3) / 5.0) + 1e-11
            // Common offsets of both frames: same heading.
            val shifted = p.map { ControlPoint(it.id, CalibrationPoint(it.source.eastM + 1234.5, it.source.northM - 987.25, it.source.upM),
                CalibrationPoint(it.target.eastM - 55.5, it.target.northM + 77.0, it.target.upM + 3.0), it.weight) }
            assertTrue(abs(angleDiffDeg(base.headingDeg, ControlPointCalibration.fitHeading(shifted).transform.headingDeg)) <= tol)
            val scaled = p.map { ControlPoint(it.id, it.source, it.target, it.weight * 1e-120) }
            assertTrue(abs(angleDiffDeg(base.headingDeg, ControlPointCalibration.fitHeading(scaled).transform.headingDeg)) <= tol)
            val reordered = ControlPointCalibration.fitHeading(p.reversed()).transform
            assertTrue(abs(angleDiffDeg(base.headingDeg, reordered.headingDeg)) <= tol)
            // Evaluating a fixed transform on check points never refits it.
            val r = ControlPointCalibration.evaluate(base, p.take(2))
            assertEquals(2, r.residuals.size)
        }
    }

    @Test fun `translation fits are invariant to common offsets`() {
        for (p in scenarios()) {
            val t = ControlPointCalibration.fitTranslation(p).transform.translation
            val d = 3.3e5
            val moved = p.map { ControlPoint(it.id, CalibrationPoint(it.source.eastM + d, it.source.northM, it.source.upM), CalibrationPoint(it.target.eastM + d, it.target.northM, it.target.upM), it.weight) }
            val u = ControlPointCalibration.fitTranslation(moved).transform.translation
            val tol = 16 * Math.ulp(magnitude(p) + d)
            assertEquals(t.eastM, u.eastM, tol); assertEquals(t.northM, u.northM, tol)
        }
    }

    @Test fun `rigid fits give proper orthonormal rotations and recover exact transforms`() {
        repeat(60) { k ->
            val axis = doubleArrayOf(rnd.nextGaussian(), rnd.nextGaussian(), rnd.nextGaussian()).let { v -> val n = sqrt(v.sumOf { it * it }); DoubleArray(3) { v[it] / n } }
            val ang = Math.toRadians(360 * rnd.nextDouble() - 180)
            val kx = axis[0]; val ky = axis[1]; val kz = axis[2]; val c = cos(ang); val s = sin(ang)
            val r = doubleArrayOf(c + kx * kx * (1 - c), kx * ky * (1 - c) - kz * s, kx * kz * (1 - c) + ky * s,
                ky * kx * (1 - c) + kz * s, c + ky * ky * (1 - c), ky * kz * (1 - c) - kx * s,
                kz * kx * (1 - c) - ky * s, kz * ky * (1 - c) + kx * s, c + kz * kz * (1 - c))
            val truth = RigidTransform3D(r, CalibrationPoint(10 * rnd.nextGaussian(), 10 * rnd.nextGaussian(), 10 * rnd.nextGaussian()))
            val offset = if (k % 2 == 0) 0.0 else 1e6
            val pts = List(4 + k % 5) { i ->
                val src = CalibrationPoint(offset + 30 * rnd.nextGaussian(), offset + 30 * rnd.nextGaussian(), 30 * rnd.nextGaussian())
                ControlPoint("r$i", src, truth.apply(src), kotlin.math.exp(rnd.nextGaussian()))
            }
            val fit = RigidCalibration.fit(pts).transform.rotation()
            val tol = 1e-9 * (1 + offset / 30.0) * 1e-6 + 1e-11
            for (i in 0..8) close("rotation $k [$i]", r[i], fit[i], 0.0, maxOf(tol, 1e-9))
        }
    }

    @Test fun `covariance properties - relative invariant, absolute inverse, propagation PSD`() {
        for (p in scenarios().filter { it.size >= 3 }) {
            val rel = CalibrationDiagnostics.uncertainty(p, true, false) ?: continue
            val relScaled = CalibrationDiagnostics.uncertainty(p.map { ControlPoint(it.id, it.source, it.target, it.weight * 1e8) }, true, false)!!
            val a = rel.centredParameterCovariance(); val b = relScaled.centredParameterCovariance()
            val abs1 = CalibrationDiagnostics.uncertainty(p, true, true)!!.centredParameterCovariance()
            val scale = (0..3).maxOf { abs1[5 * it] }
            // Exact controls leave σ̂₀² at roundoff (~1e-30), where relative covariance carries no information.
            if (a[0] > 1e-20 * abs1[0]) {
                val relScale = (0..3).maxOf { a[5 * it] }
                for (i in a.indices) close("relative invariance", a[i], b[i], 1e-8, 1e-8 * relScale)
            }
            val abs2 = CalibrationDiagnostics.uncertainty(p.map { ControlPoint(it.id, it.source, it.target, it.weight * 4.0) }, true, true)!!.centredParameterCovariance()
            for (i in abs1.indices) close("absolute ∝ 1/w", abs1[i] / 4.0, abs2[i], 1e-10, 1e-10 * scale)
            // Propagated covariances are valid (constructor validates PSD) and symmetric for points near and far.
            for (d in listOf(0.0, 100.0, 5000.0)) {
                val c = rel.propagatedWithIndependentPoint(CalibrationPoint(rel.centroid.eastM + d, rel.centroid.northM - d, rel.centroid.upM), CartesianCovariance(1e-4, 4e-4, 9e-4, 1e-4, 0.0, -1e-4))
                val m = c.matrix(); assertTrue(m[1] == m[3] && m[2] == m[6] && m[5] == m[7])
            }
        }
    }

    @Test fun `returned collections and arrays are defensive copies`() {
        val p = scenarios().first { it.size >= 3 }
        val u = CalibrationDiagnostics.uncertainty(p, true, true)!!
        val c = u.parameterCovariance(); c[0] = -1.0
        assertTrue(u.parameterCovariance()[0] > 0)
        val cc = u.centredParameterCovariance(); cc[0] = -1.0
        assertTrue(u.centredParameterCovariance()[0] > 0)
        val rigid = RigidCalibration.fit(p).transform
        val r = rigid.rotation(); r[0] = 99.0
        assertTrue(rigid.rotation()[0] <= 1.0)
        val rows = rigid.rotation(); val built = RigidTransform3D(rows, CalibrationPoint(0.0, 0.0, 0.0)); rows[0] = 5.0
        assertTrue(built.rotation()[0] <= 1.0)
    }
}
