package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.objective
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.ulp
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Weighted Horn quaternion alignment against a weighted Kabsch / SVD reference with det(R) = +1 enforced
 * (fixture calibration/rigid.txt). Rotations are compared as matrices (so q and −q are the same rotation); where the
 * optimum is nearly ambiguous the weighted objective is compared as well.
 */
class RigidCalibrationReferenceTest {
    private val cases = CalibrationReferenceVectors.load("rigid.txt")

    private fun spread(c: CalCase): Double {
        val s = c.d("src"); val n = s.size / 3
        val m = DoubleArray(3) { k -> (0 until n).sumOf { s[3 * it + k] } / n }
        return sqrt((0 until n).sumOf { i -> (0..2).sumOf { k -> (s[3 * i + k] - m[k]).let { it * it } } } / n)
    }

    /** RMS spread along the weakest observed axis, √(σ₂ / Σw) from the Kabsch singular values (the third may be 0 for
     * planar controls, which still determine the rotation). */
    private fun weakSpread(c: CalCase): Double {
        val sv = c.d("singular_values").sortedDescending()
        return sqrt(sv[1] / c.d("w").sum())
    }

    @Test fun `rotation, translation and objective match weighted Kabsch`() {
        for (c in cases.filter { it.expect == null }) {
            val f = RigidCalibration.fit(c.controls())
            val r = f.transform.rotation(); val ref = c.d("rotation")
            // Coordinates carry ~ulp(M), so the rotation is determined to ~ulp(M) / (spread along the weakest axis).
            val tol = 256 * ulp(c.magnitude) / minOf(spread(c), weakSpread(c)) + 1e-13
            val fro = sqrt(r.indices.sumOf { (r[it] - ref[it]) * (r[it] - ref[it]) })
            assertTrue("$c ‖R − R_ref‖ = $fro (tol $tol)", fro <= tol)
            val t = c.d("translation")
            val tTol = tol * c.magnitude + 64 * ulp(c.magnitude)
            close("$c tE", t[0], f.transform.translation.eastM, 0.0, tTol)
            close("$c tN", t[1], f.transform.translation.northM, 0.0, tTol)
            close("$c tU", t[2], f.transform.translation.upM, 0.0, tTol)
            val w = c.d("w")
            val obj = objective(f.fitResiduals, w)
            // Optimality: never worse than the reference beyond roundoff.
            assertTrue("$c objective ${obj} vs ${c.scalar("objective")}", obj <= c.scalar("objective") * (1 + 1e-8) + w.sum() * (tTol * tTol + 1e-24))
        }
    }

    @Test fun `rotations are proper, orthonormal and distance-preserving, inverse consistent`() {
        for (c in cases.filter { it.expect == null }) {
            val t = RigidCalibration.fit(c.controls()).transform
            val r = t.rotation()
            for (i in 0..2) for (j in 0..2)
                close("$c RRᵀ[$i,$j]", if (i == j) 1.0 else 0.0, (0..2).sumOf { r[3 * i + it] * r[3 * j + it] }, 0.0, 1e-14)
            val det = r[0] * (r[4] * r[8] - r[5] * r[7]) - r[1] * (r[3] * r[8] - r[5] * r[6]) + r[2] * (r[3] * r[7] - r[4] * r[6])
            close("$c det", 1.0, det, 0.0, 1e-14)
            val pts = c.controls().map { it.source }
            for (i in pts.indices) {
                val back = t.inverse(t.apply(pts[i]))
                close("$c inverse", pts[i].eastM, back.eastM, 0.0, 64 * ulp(c.magnitude))
                close("$c inverse", pts[i].upM, back.upM, 0.0, 64 * ulp(c.magnitude))
                if (i > 0) {
                    val a = t.apply(pts[i]); val b = t.apply(pts[i - 1])
                    fun d(x: CalibrationPoint, y: CalibrationPoint) = sqrt((x.eastM - y.eastM).let { it * it } + (x.northM - y.northM).let { it * it } + (x.upM - y.upM).let { it * it })
                    close("$c distance", d(pts[i], pts[i - 1]), d(a, b), 1e-13, 64 * ulp(c.magnitude))
                }
            }
        }
    }

    @Test fun `degenerate configurations are rejected as insufficient geometry`() {
        for (c in cases.filter { it.expect != null }) {
            val e = assertThrows("$c", InsufficientControlGeometryException::class.java) { RigidCalibration.fit(c.controls()) }
            val want = mapOf("collinear" to "ollinear", "coincident" to "oincident", "ambiguous" to "mbiguous")[c.expect]!!
            assertTrue("$c: ${e.message}", e.message!!.contains(want))
        }
        assertThrows(InsufficientControlGeometryException::class.java) { RigidCalibration.fit(cases.first().controls().take(2)) }
    }

    @Test fun `a small but non-negligible off-line weight is a valid weighted optimum`() {
        // 1e-6 off the line: accepted, and equal to the weighted Kabsch optimum (checked above); 1e-30 is rejected.
        val c = cases.single { it.name == "small_weight_off_line" }
        assertTrue(abs(RigidCalibration.fit(c.controls()).fitResiduals.spatialRmsM) < 1e-9)
    }

    @Test fun `weights rescale without changing the fit`() {
        for (c in cases.filter { it.expect == null }) {
            val a = RigidCalibration.fit(c.controls()).transform.rotation()
            val b = RigidCalibration.fit(c.controls(c.d("w").map { it * 1e-200 }.toDoubleArray())).transform.rotation()
            for (i in 0..8) close("$c ×1e-200 [$i]", a[i], b[i], 0.0, 1e-12)
        }
    }
}
