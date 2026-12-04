package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.geometry.AbsoluteOrientation
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * [RigidCalibration] (geokit-ar, the registration solver the app uses) against [AbsoluteOrientation.rigid] (geokit-core,
 * the generic solver behind RANSAC, which cannot depend on geokit-ar). Both minimise Σ wᵢ‖R aᵢ + t − bᵢ‖².
 */
class RigidSolverEquivalenceTest {
    private fun v(p: CalibrationPoint) = Vector3(p.eastM, p.northM, p.upM)

    private fun maxEntryDiff(a: DoubleArray, b: DoubleArray) = a.indices.maxOf { kotlin.math.abs(a[it] - b[it]) }

    private fun compare(points: List<ControlPoint>): Pair<Double, Double> {
        val ar = RigidCalibration.fit(points).transform
        val core = AbsoluteOrientation.rigid(points.map { v(it.source) }, points.map { v(it.target) }, DoubleArray(points.size) { points[it].weight })!!
        val dr = maxEntryDiff(ar.rotation(), core.rotation.matrixRowMajor())
        val dt = (v(ar.translation) - core.translation).norm
        return dr to dt
    }

    @Test fun agreeOnRandomWeightedNoisyControlSets() {
        val rnd = Random(2024)
        var worstR = 0.0; var worstT = 0.0
        repeat(300) {
            val n = 3 + rnd.nextInt(10)
            val rot = Rotation3.fromAxisAngle(Vector3(rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0)).unit(), rnd.nextDouble(-3.0, 3.0))
            val t = Vector3(rnd.nextDouble(-500.0, 500.0), rnd.nextDouble(-500.0, 500.0), rnd.nextDouble(-50.0, 50.0))
            val pts = (0 until n).map { i ->
                val a = Vector3(rnd.nextDouble(-60.0, 60.0), rnd.nextDouble(-60.0, 60.0), rnd.nextDouble(-5.0, 5.0))
                val b = rot.apply(a) + t + Vector3(rnd.nextDouble(-0.02, 0.02), rnd.nextDouble(-0.02, 0.02), rnd.nextDouble(-0.02, 0.02))
                ControlPoint("p$i", CalibrationPoint(a.x, a.y, a.z), CalibrationPoint(b.x, b.y, b.z), rnd.nextDouble(0.2, 5.0))
            }
            val (dr, dt) = compare(pts)
            worstR = maxOf(worstR, dr); worstT = maxOf(worstT, dt)
        }
        // Same optimum: rotation entries to 1e-10 and translation to 1e-8 m (lever arm ≤ 120 m, offsets ≤ 500 m).
        assertTrue("rotation $worstR", worstR < 1e-10)
        assertTrue("translation $worstT", worstT < 1e-8)
    }

    @Test fun bothRejectCollinearControls() {
        val line = (0 until 4).map { i -> ControlPoint("p$i", CalibrationPoint(i * 10.0, 0.0, 0.0), CalibrationPoint(0.0, i * 10.0, 0.0)) }
        assertTrue(runCatching { RigidCalibration.fit(line) }.isFailure)
        assertNull(AbsoluteOrientation.rigid(line.map { v(it.source) }, line.map { v(it.target) }))
    }

    @Test fun nearlyCollinearControlsAgreeAfterRefinement() {
        // A 30 m line with one control 0.1 mm off it: Horn's 4×4 eigenproblem alone carries roundoff of order eps/gap.
        val rot = Rotation3.fromAxisAngle(Vector3(0.3, -0.2, 0.9).unit(), 0.8)
        val src = listOf(Vector3(0.0, 0.0, 0.0), Vector3(10.0, 0.0, 0.0), Vector3(20.0, 1e-4, 0.0), Vector3(30.0, 0.0, 0.0))
        val pts = src.mapIndexed { i, a -> val b = rot.apply(a) + Vector3(100.0, 200.0, 5.0); ControlPoint("p$i", CalibrationPoint(a.x, a.y, a.z), CalibrationPoint(b.x, b.y, b.z)) }
        val ar = RigidCalibration.fit(pts).transform
        val core = AbsoluteOrientation.rigid(pts.map { v(it.source) }, pts.map { v(it.target) })!!
        val truth = rot.matrixRowMajor()
        val arErr = maxEntryDiff(ar.rotation(), truth); val coreErr = maxEntryDiff(core.rotation.matrixRowMajor(), truth)
        println("near-collinear rotation error: RigidCalibration $arErr, AbsoluteOrientation $coreErr")
        assertTrue("RigidCalibration $arErr", arErr < 1e-9)
        assertTrue("AbsoluteOrientation $coreErr", coreErr < 1e-9)
        assertEquals(0.0, maxEntryDiff(ar.rotation(), core.rotation.matrixRowMajor()), 2e-9)
    }

    @Test fun bothRejectAnAmbiguousMirroredSymmetricSet() {
        // An octahedron mirrored in x: S = Σ a bᵀ = diag(−2, 2, 2), so Horn's matrix is diag(2, −6, 2, 2) and the identity
        // and the half-turns about y and z fit equally well. (A planar set mirrored is not ambiguous: it is a half-turn.)
        val src = listOf(Vector3(1.0, 0.0, 0.0), Vector3(-1.0, 0.0, 0.0), Vector3(0.0, 1.0, 0.0), Vector3(0.0, -1.0, 0.0),
            Vector3(0.0, 0.0, 1.0), Vector3(0.0, 0.0, -1.0))
        val dst = src.map { Vector3(-it.x, it.y, it.z) }
        val pts = src.indices.map { ControlPoint("p$it", CalibrationPoint(src[it].x, src[it].y, src[it].z), CalibrationPoint(dst[it].x, dst[it].y, dst[it].z)) }
        assertTrue(runCatching { RigidCalibration.fit(pts) }.isFailure)
        assertNull(AbsoluteOrientation.rigid(src, dst))
    }
}
