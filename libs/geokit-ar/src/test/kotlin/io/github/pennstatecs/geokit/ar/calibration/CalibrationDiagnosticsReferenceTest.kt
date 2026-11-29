package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.angleDiffDeg
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.maxAbs
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.residualsOf
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.ulp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Residual statistics, parameter / prediction covariance, leave-one-out, geometry and robust fitting against the NumPy /
 * SciPy references (fixtures residuals.txt, covariance.txt, leave_one_out.txt, geometry.txt, robust.txt).
 */
class CalibrationDiagnosticsReferenceTest {
    private val residualCases = CalibrationReferenceVectors.load("residuals.txt")
    private val covCases = CalibrationReferenceVectors.load("covariance.txt")
    private val looCases = CalibrationReferenceVectors.load("leave_one_out.txt")
    private val geometryCases = CalibrationReferenceVectors.load("geometry.txt")
    private val robustCases = CalibrationReferenceVectors.load("robust.txt")

    private fun fixedTransform(c: CalCase) = c.d("translation").let { HeadingTransform(c.scalar("heading_deg"), CalibrationPoint(it[0], it[1], it[2])) }

    // ------------------------------------------------------------------------------------------- residuals
    @Test fun `residual statistics of a fixed transform match numpy, ids and order preserved`() {
        for (c in residualCases) {
            val controls = c.controls()
            val r = ControlPointCalibration.evaluate(fixedTransform(c), controls)
            val tol = 64 * ulp(c.magnitude)
            assertEquals("$c ids in input order", controls.map { it.id }, r.residuals.map { it.id })
            val ref = c.d("residuals")
            residualsOf(r).forEachIndexed { i, v -> close("$c residual $i", ref[i], v, 0.0, tol) }
            r.residuals.forEachIndexed { i, res ->
                close("$c horizontal $i", c.d("horizontal")[i], res.horizontalM, 0.0, tol)
                close("$c spatial $i", c.d("spatial")[i], res.spatialM, 0.0, tol)
            }
            close("$c horizontal RMS", c.scalar("horizontal_rms"), r.horizontalRmsM, 1e-12, tol)
            close("$c vertical RMS", c.scalar("vertical_rms"), r.verticalRmsM, 1e-12, tol)
            close("$c spatial RMS", c.scalar("spatial_rms"), r.spatialRmsM, 1e-12, tol)
            close("$c max", c.scalar("max_spatial"), r.maxSpatialM, 1e-12, tol)
            // Weight-scale invariance of the statistics.
            val scaled = ControlPointCalibration.evaluate(fixedTransform(c), c.controls(c.d("w").map { it * 1e100 }.toDoubleArray()))
            close("$c RMS ×1e100", r.spatialRmsM, scaled.spatialRmsM, 1e-14)
        }
    }

    @Test fun `residual reports are immutable snapshots`() {
        val c = residualCases.first()
        val r = ControlPointCalibration.evaluate(fixedTransform(c), c.controls())
        assertThrows(UnsupportedOperationException::class.java) { (r.residuals as MutableList<ControlResidual>).clear() }
    }

    // ------------------------------------------------------------------------------------------ covariance
    private fun cov3(v: DoubleArray, off: Int) = DoubleArray(9) { v[off + it] }

    @Test fun `parameter covariance matches the reference for absolute and relative weights`() {
        for (c in covCases) {
            val heading = c.scalar("heading") == 1.0
            val n = if (heading) 4 else 3
            val known = c.d("known_cov")
            // QR on a design whose columns can differ by the coordinate magnitude: relative accuracy ~ κ·eps.
            val tol = 1e-13 * c.scalar("condition") + 1e-12
            val abs = CalibrationDiagnostics.uncertainty(c.controls(), heading, absoluteWeights = true)!!
            val got = abs.parameterCovariance()
            assertEquals(n * n, got.size)
            for (i in got.indices) close("$c known[$i]", known[i], got[i], tol, tol * maxAbs(known))
            val est = c.dOrNull("estimated_cov")
            val rel = CalibrationDiagnostics.uncertainty(c.controls(), heading, absoluteWeights = false)
            if (est == null) assertNull("$c: no redundancy → no relative covariance", rel)
            else if (est[0] < 1e-20 * known[0]) {
                // Exact controls: σ̂₀² is roundoff (~1e-30); only its order of magnitude is meaningful.
                assertTrue("$c roundoff-level σ̂₀²", rel!!.parameterCovariance()[0] < 1e-20 * known[0])
            } else rel!!.parameterCovariance().forEachIndexed { i, v -> close("$c estimated[$i]", est[i], v, 1e-6 + tol, (1e-6 + tol) * maxAbs(est)) }
        }
    }

    @Test fun `relative covariance is weight-scale invariant, absolute covariance scales inversely`() {
        for (c in covCases.filter { it.dOrNull("estimated_cov") != null }) {
            val heading = c.scalar("heading") == 1.0
            val k = 1e6
            val scaled = c.controls(c.d("w").map { it * k }.toDoubleArray())
            val a = CalibrationDiagnostics.uncertainty(c.controls(), heading, false)!!.parameterCovariance()
            val b = CalibrationDiagnostics.uncertainty(scaled, heading, false)!!.parameterCovariance()
            for (i in a.indices) close("$c relative ×$k", a[i], b[i], 1e-9, 1e-9 * maxAbs(a))
            val x = CalibrationDiagnostics.uncertainty(c.controls(), heading, true)!!.parameterCovariance()
            val y = CalibrationDiagnostics.uncertainty(scaled, heading, true)!!.parameterCovariance()
            for (i in x.indices) close("$c absolute ×$k", x[i] / k, y[i], 1e-9, 1e-9 * maxAbs(x) / k)
        }
    }

    @Test fun `prediction covariance matches J C Jᵀ, with the source covariance rotated before it is added`() {
        for (c in covCases) {
            val heading = c.scalar("heading") == 1.0
            val u = CalibrationDiagnostics.uncertainty(c.controls(), heading, absoluteWeights = true)!!
            val pts = c.d("prediction_points"); val want = c.d("prediction_known"); val wantP = c.d("prediction_with_point")
            val pc = c.d("point_cov")
            val pointCov = CartesianCovariance(pc[0], pc[4], pc[8], pc[1], pc[2], pc[5])
            val tol = 1e-12 * c.scalar("condition") + 1e-10
            for (k in 0 until pts.size / 3) {
                val p = CalibrationPoint(pts[3 * k], pts[3 * k + 1], pts[3 * k + 2])
                val a = u.propagated(p).matrix(); val e = cov3(want, 9 * k)
                val scale = maxOf(e[0], e[4], e[8])
                for (i in 0..8) close("$c point $k [$i]", e[i], a[i], tol, tol * scale)
                val b = u.propagatedWithIndependentPoint(p, pointCov).matrix(); val f = cov3(wantP, 9 * k)
                val scaleP = maxOf(f[0], f[4], f[8])
                for (i in 0..8) close("$c point+source $k [$i]", f[i], b[i], tol, tol * scaleP)
                assertTrue("$c symmetric", a[1] == a[3] && a[2] == a[6] && a[5] == a[7])
            }
        }
    }

    @Test fun `heading uncertainty grows with distance from the controls but is minimal near the centroid`() {
        val c = covCases.single { it.name == "heading_asymmetric" }
        val u = CalibrationDiagnostics.uncertainty(c.controls(), true, true)!!
        val pts = c.d("prediction_points")
        val centroid = CalibrationPoint(pts[0], pts[1], pts[2])
        fun h(p: CalibrationPoint) = u.propagated(p).let { it.xx + it.yy }
        // Along one direction, beyond the network, the horizontal variance increases with distance.
        val far = (1..5).map { k -> h(CalibrationPoint(centroid.eastM + 100.0 * k, centroid.northM, centroid.upM)) }
        assertTrue(far.zipWithNext().all { (a, b) -> b > a })
        assertTrue(h(centroid) <= far.first())
    }

    // ------------------------------------------------------------------------------------------ leave one out
    @Test fun `leave-one-out matches an independent refit without each control`() {
        for (c in looCases) {
            val heading = c.scalar("heading") == 1.0
            val controls = c.controls()
            val before = controls.map { Triple(it.id, it.source.eastM, it.weight) }
            val held = CalibrationDiagnostics.leaveOneOut(controls, heading)
            assertEquals("$c order and ids", controls.map { it.id }, held.map { it.id })
            val ref = c.d("held_out"); val unavailable = c.strings("unavailable")
            held.forEachIndexed { i, h ->
                if (unavailable[i] == "1") {
                    assertNull("$c ${h.id} should be unavailable", h.residual)
                    assertTrue("$c ${h.id} reason", h.unavailableReason!!.isNotBlank())
                } else {
                    assertNull("$c ${h.id}: ${h.unavailableReason}", h.unavailableReason)
                    val d = h.residual!!.delta
                    val tol = 1e-9 * (1 + c.magnitude)
                    close("$c ${h.id} E", ref[3 * i], d.eastM, 0.0, tol)
                    close("$c ${h.id} N", ref[3 * i + 1], d.northM, 0.0, tol)
                    close("$c ${h.id} U", ref[3 * i + 2], d.upM, 0.0, tol)
                }
            }
            assertEquals("$c inputs untouched", before, controls.map { Triple(it.id, it.source.eastM, it.weight) })
        }
    }

    @Test fun `the held-out control is completely excluded from its fit`() {
        val c = looCases.single { it.name == "heading_single_error" }
        val controls = c.controls()
        val gross = CalibrationDiagnostics.leaveOneOut(controls, true).single { it.id == "gross" }.residual!!
        // Moving the held-out control's target by any amount changes its residual by exactly that amount.
        val moved = controls.map { if (it.id == "gross") ControlPoint(it.id, it.source, CalibrationPoint(it.target.eastM + 7.0, it.target.northM, it.target.upM), it.weight) else it }
        val again = CalibrationDiagnostics.leaveOneOut(moved, true).single { it.id == "gross" }.residual!!
        close("excluded", gross.delta.eastM + 7.0, again.delta.eastM, 0.0, 1e-9)
    }

    @Test fun `only insufficient geometry becomes a per-point failure`() {
        val p = CalibrationPoint(0.0, 0.0, 0.0)
        // A held-out control whose residual overflows is a numerical failure, not "insufficient geometry".
        val overflow = listOf(ControlPoint("a", p, p), ControlPoint("b", CalibrationPoint(1.0, 0.0, 0.0), CalibrationPoint(1.0, 0.0, 0.0)),
            ControlPoint("x", CalibrationPoint(-1.7e308, 0.0, 0.0), CalibrationPoint(1.7e308, 0.0, 0.0)))
        assertThrows(IllegalArgumentException::class.java) { CalibrationDiagnostics.leaveOneOut(overflow, false) }
    }

    // ---------------------------------------------------------------------------------------------- geometry
    @Test fun `geometry metrics match numpy and high-precision references`() {
        for (c in geometryCases) {
            val g = CalibrationDiagnostics.geometry(c.controls())
            assertEquals(c.scalar("count").toInt(), g.count)
            val mag = ulp(c.magnitude)
            close("$c RMS radius", c.scalar("rms_radius"), g.rmsRadiusM, 1e-12, 64 * mag)
            close("$c major", c.scalar("major_spread"), g.majorSpreadM, 1e-12, 64 * mag)
            // The minor spread is accurate to ~ulp(M) in coordinates (it is summed from projections), not ~sqrt(eps)·major.
            close("$c minor", c.scalar("minor_spread"), g.minorSpreadM, 1e-9, 256 * mag)
            if (g.majorSpreadM > 0) close("$c ratio", c.scalar("minor_spread") / c.scalar("major_spread"), g.spreadRatio!!, 1e-9, 256 * mag / g.majorSpreadM)
            else assertNull(g.spreadRatio)
        }
    }

    @Test fun `geometry is weight-scale invariant`() {
        for (c in geometryCases) {
            val a = CalibrationDiagnostics.geometry(c.controls())
            val b = CalibrationDiagnostics.geometry(c.controls(c.d("w").map { it * 1e-200 }.toDoubleArray()))
            close("$c", a.majorSpreadM, b.majorSpreadM, 1e-14, 1e-300)
            close("$c", a.minorSpreadM, b.minorSpreadM, 1e-12, 64 * ulp(c.magnitude))
        }
    }

    // ------------------------------------------------------------------------------------------------ robust
    private fun huber(d: Double, k: Double) = if (d <= k) 0.5 * d * d else k * d - 0.5 * k * k

    private fun huberObjective(r: ResidualReport, w: DoubleArray, k: Double) = r.residuals.indices.sumOf { w[it] * huber(r.residuals[it].spatialM, k) }

    @Test fun `robust heading reaches the SciPy Huber optimum`() {
        for (c in robustCases) {
            val k = c.scalar("cutoff"); val w = c.d("w")
            val rob = CalibrationDiagnostics.robustHeading(c.controls(), k, maxIterations = 1000)
            assertTrue("$c converged", rob.converged)
            val obj = huberObjective(rob.fit.fitResiduals, w, k)
            // GeoKit's IRLS optimum is at least as good as SciPy's, within optimiser tolerance.
            assertTrue("$c Huber objective $obj vs scipy ${c.scalar("huber_objective")}", obj <= c.scalar("huber_objective") * (1 + 1e-7) + 1e-12)
            assertTrue("$c heading", abs(angleDiffDeg(rob.fit.transform.headingDeg, c.scalar("heading_deg"))) < 1e-4)
            // Every control is still reported, in order; multipliers are consistent with the returned fit.
            assertEquals(c.controls().map { it.id }, rob.fit.fitResiduals.residuals.map { it.id })
            val m = rob.weightMultipliers()
            rob.fit.fitResiduals.residuals.forEachIndexed { i, res ->
                val implied = if (res.spatialM <= k) 1.0 else k / res.spatialM
                close("$c multiplier $i", implied, m[i], 0.0, 1e-6)
            }
            val ref = c.d("multipliers")
            for (i in m.indices) close("$c multiplier vs scipy $i", ref[i], m[i], 0.0, 1e-4)
            // Improvement over the least-squares fit on the robust objective.
            assertTrue("$c improves the Huber objective", obj <= c.scalar("ls_huber_objective") + 1e-15)
        }
    }

    @Test fun `robust fitting reports iterations, keeps original weights and handles extreme residuals`() {
        val c = robustCases.single { it.name == "single_outlier" }
        val controls = c.controls()
        val one = CalibrationDiagnostics.robustHeading(controls, c.scalar("cutoff"), maxIterations = 1)
        assertEquals(1, one.iterations); assertTrue(!one.converged)
        assertTrue(controls.all { it.weight == 1.0 })
        // A residual of 1e300 m drives its multiplier below the double range relative to the weight; it is floored, not lost.
        val wild = controls.mapIndexed { i, p -> if (i == 0) ControlPoint(p.id, p.source, CalibrationPoint(1e300, p.target.northM, p.target.upM), p.weight) else p }
        val r = CalibrationDiagnostics.robustHeading(wild, 1e-30, maxIterations = 200)
        assertEquals(wild.size, r.weightMultipliers().size)
        assertTrue(r.weightMultipliers()[0] < 1e-300)
        for (bad in listOf(0.0, -1.0, Double.NaN)) assertThrows(IllegalArgumentException::class.java) { CalibrationDiagnostics.robustHeading(controls, bad) }
        assertThrows(IllegalArgumentException::class.java) { CalibrationDiagnostics.robustHeading(controls, 0.05, maxIterations = 0) }
        // Returned multipliers are a copy.
        one.weightMultipliers()[0] = -5.0
        assertTrue(one.weightMultipliers()[0] >= 0.0)
    }
}
