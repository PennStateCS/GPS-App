package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Integration parity between the two GeoKit lines merged on the combined branch:
 *  - geokit-core `geometry` (the forward-development line) supplies the rotation **representation**
 *    [Rotation3] (quaternion, row-major matrix, `apply(v) = R·v`).
 *  - geokit-ar `calibration` (the advanced-registration line) supplies the correspondence **solver**
 *    [RigidCalibration]/[SimilarityCalibration] (Horn's method), documented as `target = s·R·source + t`,
 *    R proper and row-major.
 *
 * They are complementary layers, not duplicate algorithms, so they are not consolidated into one. This
 * test pins the one primitive they share — the proper-rotation convention — so the two modules can never
 * drift to different handedness or storage order: a rotation built in core, used to synthesize exact
 * control correspondences, must be recovered bit-for-convention by the AR solver.
 */
class RotationConventionParityTest {
    private fun matrixOf(core: Rotation3): DoubleArray = core.matrixRowMajor()

    private fun controlsFor(core: Rotation3, scale: Double, tx: Double, ty: Double, tz: Double): List<ControlPoint> {
        // Four well-spread, non-coplanar source points so the rigid/similarity fit is fully determined.
        val sources = listOf(
            Vector3(1.0, 0.0, 0.0), Vector3(0.0, 2.0, 0.0), Vector3(0.0, 0.0, 3.0), Vector3(-1.5, 1.0, -2.0),
        )
        return sources.mapIndexed { i, s ->
            val t = core.apply(s) * scale + Vector3(tx, ty, tz)
            ControlPoint(
                id = "p$i",
                source = CalibrationPoint(s.x, s.y, s.z),
                target = CalibrationPoint(t.x, t.y, t.z),
            )
        }
    }

    @Test fun rigidSolverRecoversTheRotationCoreRepresents() {
        val core = Rotation3.fromAxisAngle(Vector3(0.3, -0.7, 0.5), 0.9)
        val expected = matrixOf(core)
        val recovered = RigidCalibration.fit(controlsFor(core, scale = 1.0, tx = 10.0, ty = -5.0, tz = 3.0)).transform.rotation()
        assertEquals("rotation matrix length (row-major 3x3)", 9, recovered.size)
        for (k in 0 until 9) {
            assertEquals("rotation element $k must agree across geokit-core and geokit-ar", expected[k], recovered[k], 1e-9)
        }
    }

    @Test fun similaritySolverRecoversTheSameRotationAndUnitScale() {
        val core = Rotation3.fromAxisAngle(Vector3(-0.2, 0.4, 0.88), 2.3)
        val expected = matrixOf(core)
        val fit = SimilarityCalibration.fit(controlsFor(core, scale = 1.0, tx = -4.0, ty = 7.0, tz = 1.0), minScale = 0.5, maxScale = 2.0)
        val recovered = fit.transform.rotation()
        for (k in 0 until 9) {
            assertEquals("similarity rotation element $k must agree with core", expected[k], recovered[k], 1e-9)
        }
    }

    @Test fun similaritySolverRecoversAKnownScale() {
        val core = Rotation3.fromAxisAngle(Vector3(0.1, 0.1, 1.0), -0.6)
        val fit = SimilarityCalibration.fit(controlsFor(core, scale = 1.37, tx = 2.0, ty = 2.0, tz = -9.0), minScale = 0.5, maxScale = 2.0)
        assertEquals("recovered uniform scale", 1.37, fit.transform.scale, 1e-9)
        val expected = matrixOf(core)
        val recovered = fit.transform.rotation()
        for (k in 0 until 9) {
            assertEquals("scaled-similarity rotation element $k must agree with core", expected[k], recovered[k], 1e-9)
        }
        assertTrue("a determined 3D similarity resolves handedness", fit.handednessResolved)
    }
}
