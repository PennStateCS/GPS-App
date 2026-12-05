package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import io.github.pennstatecs.geokit.ar.calibration.RigidTransform3D
import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Milestone E/F: the full-3D rigid fit (E) and similarity scale (F). Proves the rigid solution is a
 * strict generalisation of the heading-only path (horizontal control → same mapping, `tiltDeg ≈ 0`),
 * recovers a known 3D rotation and a known scale, and that the ENU→EUS working-frame bridge is exact.
 * Pure JVM; the calibration maths is Android-free.
 */
class AdvancedRegistrationTest {

    private fun cp(e: Double, n: Double, u: Double) = CalibrationPoint(e, n, u)

    private fun controls(sources: List<CalibrationPoint>, map: (CalibrationPoint) -> CalibrationPoint) =
        sources.mapIndexed { i, s -> ControlPoint("c$i", s, map(s)) }

    private val sources3d = listOf(
        cp(0.0, 0.0, 0.0), cp(10.0, 0.0, 1.0), cp(0.0, 10.0, -2.0), cp(8.0, 6.0, 3.0), cp(-5.0, 4.0, 2.0),
    )

    @Test
    fun horizontalControl_reproducesTheHeadingFit_withZeroTilt() {
        val heading = HeadingTransform(37.5, cp(1.5, -2.0, 0.0))
        val fit = controls(sources3d) { heading.apply(it) }
        val s = AdvancedRegistration.solve(fit)
        // The exact heading data is reproduced by the full rigid fit to rounding.
        for (c in fit) {
            val q = s.rigid.apply(c.source)
            assertEquals(c.target.eastM, q.eastM, 1e-6)
            assertEquals(c.target.northM, q.northM, 1e-6)
            assertEquals(c.target.upM, q.upM, 1e-6)
        }
        assertTrue("tiltDeg=${s.tiltDeg}", s.tiltDeg < 1e-3)
        assertTrue(s.fitResiduals.spatialRmsM < 1e-6)
    }

    @Test
    fun recoversAKnown3dRotationAndTranslation() {
        val r = Rotation3.fromAxisAngle(Vector3(0.3, 1.0, 0.2), Math.toRadians(18.0))
        val truth = RigidTransform3D(r.matrixRowMajor(), cp(2.0, -1.0, 0.5))
        val fit = controls(sources3d) { truth.apply(it) }
        val s = AdvancedRegistration.solve(fit)
        for (c in fit) {
            val q = s.rigid.apply(c.source)
            assertEquals(c.target.eastM, q.eastM, 1e-6)
            assertEquals(c.target.northM, q.northM, 1e-6)
            assertEquals(c.target.upM, q.upM, 1e-6)
        }
        // A genuine out-of-level rotation registers as nonzero tilt.
        assertTrue("tiltDeg=${s.tiltDeg}", s.tiltDeg > 1.0)
    }

    @Test
    fun workingFrameBridge_mapsEusSourceToEusTarget() {
        val r = Rotation3.fromAxisAngle(Vector3(0.2, 0.7, 1.0), Math.toRadians(25.0))
        val rigid = RigidTransform3D(r.matrixRowMajor(), cp(-3.0, 4.0, 1.25))
        val working = with(AdvancedRegistration) { rigid.toWorkingFrame() }
        for (p in sources3d) {
            val src = ArFrames.enuToAnchor(p.eastM, p.northM, p.upM)
            val t = rigid.apply(p)
            val tgt = ArFrames.enuToAnchor(t.eastM, t.northM, t.upM)
            val got = working.applyPoint(Vector3(src[0], src[1], src[2]))
            assertEquals(tgt[0], got.x, 1e-9)
            assertEquals(tgt[1], got.y, 1e-9)
            assertEquals(tgt[2], got.z, 1e-9)
        }
    }

    @Test
    fun similarityScale_isReportedButNotApplied() {
        val scale = 1.0005 // +500 ppm
        val fit = controls(sources3d) { cp(scale * it.eastM + 1.0, scale * it.northM - 2.0, scale * it.upM + 0.5) }
        val s = AdvancedRegistration.solve(fit, minScale = 0.999, maxScale = 1.001)
        val ack = requireNotNull(s.scale)
        assertEquals(500.0, ack.scalePpm, 2.0)
        assertTrue(ack.withinRange)
        // The rigid solution itself does not absorb the scale (it stays a proper rotation + translation);
        // a pure-scale target leaves a systematic rigid residual, which is the point of "acknowledge".
        assertTrue(s.fitResiduals.spatialRmsM > 1e-4)
    }

    @Test
    fun similarityScale_outsideRange_isFlagged() {
        val scale = 1.05 // +50000 ppm, well outside a ±0.1 % range
        val fit = controls(sources3d) { cp(scale * it.eastM, scale * it.northM, scale * it.upM) }
        val s = AdvancedRegistration.solve(fit, minScale = 0.999, maxScale = 1.001)
        val ack = requireNotNull(s.scale)
        assertEquals(50000.0, ack.scalePpm, 50.0)
        assertFalse(ack.withinRange)
    }
}
