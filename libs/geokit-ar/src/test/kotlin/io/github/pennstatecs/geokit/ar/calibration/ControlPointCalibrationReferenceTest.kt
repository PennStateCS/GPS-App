package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.angleDiffDeg
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.close
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.objective
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.residualsOf
import io.github.pennstatecs.geokit.ar.calibration.CalibrationReferenceVectors.ulp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Translation and heading fits against independent references (fixtures calibration/translation.txt — exact rational
 * centroids — and calibration/heading.txt — weighted 2-D Procrustes by SVD).
 *
 * Tolerances: coordinates of magnitude M carry ~ulp(M) of representation error, so translations / residuals are compared
 * to a few ulp(M); a heading is determined to ~ulp(M) / (horizontal spread) radians.
 */
class ControlPointCalibrationReferenceTest {
    private val translation = CalibrationReferenceVectors.load("translation.txt")
    private val heading = CalibrationReferenceVectors.load("heading.txt")

    private fun spread(c: CalCase): Double {
        val s = c.d("src"); val n = s.size / 3
        val me = (0 until n).sumOf { s[3 * it] } / n; val mn = (0 until n).sumOf { s[3 * it + 1] } / n
        return sqrt((0 until n).sumOf { (s[3 * it] - me) * (s[3 * it] - me) + (s[3 * it + 1] - mn) * (s[3 * it + 1] - mn) } / n)
    }

    @Test fun `translation fits equal the exact weighted centroid difference`() {
        for (c in translation) {
            val f = ControlPointCalibration.fitTranslation(c.controls())
            val tol = 8 * ulp(c.magnitude)
            val t = c.d("translation")
            close("$c tE", t[0], f.transform.translation.eastM, 0.0, tol)
            close("$c tN", t[1], f.transform.translation.northM, 0.0, tol)
            close("$c tU", t[2], f.transform.translation.upM, 0.0, tol)
            assertEquals("$c heading", 0.0, f.transform.headingDeg, 0.0)
            val r = c.d("residuals")
            residualsOf(f.fitResiduals).forEachIndexed { i, v -> close("$c residual $i (target − transformed)", r[i], v, 0.0, tol) }
            close("$c horizontal RMS", c.scalar("horizontal_rms"), f.fitResiduals.horizontalRmsM, 1e-12, tol)
            close("$c vertical RMS", c.scalar("vertical_rms"), f.fitResiduals.verticalRmsM, 1e-12, tol)
            close("$c spatial RMS", c.scalar("spatial_rms"), f.fitResiduals.spatialRmsM, 1e-12, tol)
            close("$c max", c.scalar("max_spatial"), f.fitResiduals.maxSpatialM, 1e-12, tol)
        }
    }

    @Test fun `the fitted translation minimises the weighted objective`() {
        for (c in translation) {
            val w = c.d("w"); val f = ControlPointCalibration.fitTranslation(c.controls())
            val best = objective(f.fitResiduals, w)
            close("$c objective", c.scalar("objective"), best, 1e-9, 1e-24 + 1e-9 * ulp(c.magnitude))
            // Any perturbation of the translation increases the objective (the gradient vanishes at the optimum).
            for (d in listOf(CalibrationPoint(1e-3, 0.0, 0.0), CalibrationPoint(0.0, -1e-3, 0.0), CalibrationPoint(0.0, 0.0, 1e-3))) {
                val t = f.transform.translation
                val moved = HeadingTransform(0.0, CalibrationPoint(t.eastM + d.eastM, t.northM + d.northM, t.upM + d.upM))
                assertTrue("$c perturbed", objective(ControlPointCalibration.evaluate(moved, c.controls()), w) > best)
            }
        }
    }

    @Test fun `translation is weight-scale invariant`() {
        for (c in translation) {
            val base = ControlPointCalibration.fitTranslation(c.controls()).transform.translation
            for (k in listOf(1e-150, 1e150)) {
                val t = ControlPointCalibration.fitTranslation(c.controls(c.d("w").map { it * k }.toDoubleArray())).transform.translation
                assertEquals("$c ×$k", base.eastM, t.eastM, 2 * ulp(c.magnitude)); assertEquals(base.upM, t.upM, 2 * ulp(c.magnitude))
            }
        }
    }

    @Test fun `heading fits match the SVD Procrustes reference`() {
        for (c in heading.filter { it.expect == null }) {
            val f = ControlPointCalibration.fitHeading(c.controls(), c.scalar("min_baseline"))
            val headingTolDeg = Math.toDegrees(64 * ulp(c.magnitude) / spread(c)) + 1e-12
            val dh = angleDiffDeg(f.transform.headingDeg, c.scalar("heading_deg"))
            assertTrue("$c heading Δ=$dh tol=$headingTolDeg", abs(dh) <= headingTolDeg)
            // Translation: rounding of the heading moves it by up to (heading error)·(distance of the centroid from the origin).
            val t = c.d("translation")
            val tTol = 16 * ulp(c.magnitude) + Math.toRadians(headingTolDeg) * c.magnitude
            close("$c tE", t[0], f.transform.translation.eastM, 0.0, tTol)
            close("$c tN", t[1], f.transform.translation.northM, 0.0, tTol)
            close("$c tU", t[2], f.transform.translation.upM, 0.0, 8 * ulp(c.magnitude))
            val w = c.d("w")
            val obj = objective(f.fitResiduals, w)
            // Residuals carry ~k·ulp(M) of roundoff, so the objective differs by up to 2·√(obj·Σw)·k·ulp(M).
            close("$c objective", c.scalar("objective"), obj, 1e-8, 1e-22 + 2 * sqrt(c.scalar("objective") * w.sum()) * 64 * ulp(c.magnitude))
            close("$c spatial RMS", c.scalar("spatial_rms"), f.fitResiduals.spatialRmsM, 1e-8, 64 * ulp(c.magnitude))
            if (c.has("truth_heading") && c.name != "noisy") {
                val truth = c.scalar("truth_heading")
                assertTrue("$c recovers the true heading", abs(angleDiffDeg(f.transform.headingDeg, truth)) <= headingTolDeg)
            }
        }
    }

    @Test fun `degenerate heading geometry is rejected with the right reason`() {
        for (c in heading.filter { it.expect != null }) {
            val e = assertThrows("$c", IllegalArgumentException::class.java) { ControlPointCalibration.fitHeading(c.controls(), c.scalar("min_baseline")) }
            when (c.expect) {
                "insufficient_spread" -> assertTrue("$c: ${e.message}", e is InsufficientControlGeometryException && e.message!!.contains("spread"))
                "unobservable" -> assertTrue("$c: ${e.message}", e is InsufficientControlGeometryException && e.message!!.contains("unobservable"))
                else -> error("unknown expectation ${c.expect}")
            }
        }
        // Too few controls is a geometry failure too.
        val one = heading.first { it.expect == null }.controls().take(1)
        assertTrue(assertThrows(IllegalArgumentException::class.java) { ControlPointCalibration.fitHeading(one) } is InsufficientControlGeometryException)
    }

    @Test fun `heading convention - positive is clockwise from north, scale and distances preserved, inverse consistent`() {
        val t = HeadingTransform(90.0, CalibrationPoint(0.0, 0.0, 0.0))
        val north = t.apply(CalibrationPoint(0.0, 1.0, 0.0))
        assertEquals(1.0, north.eastM, 1e-15); assertEquals(0.0, north.northM, 1e-15)          // north → east
        for (c in heading.filter { it.expect == null }) {
            val f = ControlPointCalibration.fitHeading(c.controls(), c.scalar("min_baseline")).transform
            val pts = c.controls().map { it.source }
            for (i in pts.indices) {
                val back = f.inverse(f.apply(pts[i]))
                close("$c inverse E", pts[i].eastM, back.eastM, 0.0, 8 * ulp(c.magnitude))
                close("$c inverse N", pts[i].northM, back.northM, 0.0, 8 * ulp(c.magnitude))
                close("$c inverse U", pts[i].upM, back.upM, 0.0, 8 * ulp(c.magnitude))
                if (i > 0) {
                    val a = f.apply(pts[i]); val b = f.apply(pts[i - 1])
                    close("$c distance", hypot(pts[i].eastM - pts[i - 1].eastM, pts[i].northM - pts[i - 1].northM),
                        hypot(a.eastM - b.eastM, a.northM - b.northM), 0.0, 16 * ulp(c.magnitude))
                }
            }
        }
        // Equivalent headings give the same transform.
        val a = HeadingTransform(30.0, CalibrationPoint(1.0, 2.0, 3.0)).apply(CalibrationPoint(5.0, 7.0, 1.0))
        val b = HeadingTransform(390.0 - 720.0, CalibrationPoint(1.0, 2.0, 3.0)).apply(CalibrationPoint(5.0, 7.0, 1.0))
        assertEquals(a.eastM, b.eastM, 1e-12); assertEquals(a.northM, b.northM, 1e-12)
    }

    @Test fun `invalid inputs, duplicate ids and overflow are rejected`() {
        val p = CalibrationPoint(1.0, 2.0, 3.0)
        assertThrows(IllegalArgumentException::class.java) { CalibrationPoint(Double.NaN, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { ControlPoint(" ", p, p) }
        for (w in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertThrows(IllegalArgumentException::class.java) { ControlPoint("a", p, p, w) }
        assertThrows(IllegalArgumentException::class.java) { ControlPointCalibration.fitTranslation(emptyList()) }
        assertThrows("duplicate ids", IllegalArgumentException::class.java) { ControlPointCalibration.fitTranslation(listOf(ControlPoint("a", p, p), ControlPoint("a", p, p))) }
        // A weight ratio beyond the double range cannot be represented.
        assertThrows(IllegalArgumentException::class.java) { ControlPointCalibration.fitTranslation(listOf(ControlPoint("a", p, p, 1e-300), ControlPoint("b", p, p, 1e300))) }
        // Residuals that overflow are rejected rather than reported as an infinite "measurement".
        val huge = listOf(ControlPoint("a", CalibrationPoint(-1.5e308, 0.0, 0.0), CalibrationPoint(1.5e308, 0.0, 0.0)))
        assertThrows(IllegalArgumentException::class.java) { ControlPointCalibration.evaluate(HeadingTransform(0.0, CalibrationPoint(0.0, 0.0, 0.0)), huge) }
        val wide = listOf(ControlPoint("a", p, CalibrationPoint(1.3e308, 1.3e308, 0.0)))   // finite deltas, hypot overflows
        assertThrows(IllegalArgumentException::class.java) { ControlPointCalibration.evaluate(HeadingTransform(0.0, CalibrationPoint(0.0, 0.0, 0.0)), wide) }
    }
}
