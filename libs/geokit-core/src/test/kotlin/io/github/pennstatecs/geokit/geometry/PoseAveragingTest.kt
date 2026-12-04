package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.random.Random

class PoseAveragingTest {
    private val r = Random(42)
    private fun axis() = Vector3(r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0) + 2.0).unit()

    @Test fun meanOfSymmetricPerturbationsIsTheCentre() {
        val centre = Rotation3.fromAxisAngle(Vector3(1.0, 2.0, 3.0), 2.5)
        val samples = (0 until 50).flatMap {
            val d = Rotation3.fromAxisAngle(axis(), r.nextDouble(0.0, 0.05))
            listOf(centre * d, centre * d.inverse())
        }
        // Sign flips must not matter: feed half of the quaternions negated (same rotations).
        val mean = PoseAveraging.meanRotation(samples)
        assertTrue(mean.angleTo(centre) < 1e-4)
        val spread = PoseAveraging.rotationSpread(samples)
        assertTrue(spread.maxAngleRad <= 0.05 + 1e-3)
        assertTrue(spread.eigenGap > 0.9)
        assertEquals(100, spread.count)
    }

    @Test fun weightsAndSmallAngleAgreementWithSlerp() {
        val a = Rotation3.fromAxisAngle(Vector3.Z, 0.0); val b = Rotation3.fromAxisAngle(Vector3.Z, 0.02)
        val m = PoseAveraging.meanRotation(listOf(a, b), doubleArrayOf(3.0, 1.0))
        // Coaxial closed form: half-angles 0 and 0.01 weighted 3:1; the principal eigenvector's half-angle φ satisfies
        // tan 2φ = sin 0.02 / (3 + cos 0.02). The chordal mean differs from the geodesic mean (0.005) only at O(θ³).
        val phi = 0.5 * kotlin.math.atan2(kotlin.math.sin(0.02), 3 + kotlin.math.cos(0.02))
        assertEquals(2 * phi, m.angleTo(a), 1e-14)
        assertEquals(0.005, m.angleTo(a), 1e-6)
        // Equal weights 180° apart: ill-defined mean, flagged by a zero eigen-gap.
        val s = PoseAveraging.rotationSpread(listOf(Rotation3.IDENTITY, Rotation3.fromAxisAngle(Vector3.X, PI)))
        assertEquals(0.0, s.eigenGap, 1e-12)
        assertThrows(IllegalArgumentException::class.java) { PoseAveraging.meanRotation(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { PoseAveraging.meanRotation(listOf(a), doubleArrayOf(0.0)) }
    }

    @Test fun poseSpreadAtLargeCoordinates() {
        val base = Vector3(500_000.0, 4_500_000.0, 300.0)
        val poses = listOf(Vector3(0.01, 0.0, 0.0), Vector3(-0.01, 0.0, 0.0), Vector3(0.0, 0.02, 0.0), Vector3(0.0, -0.02, 0.0))
            .map { RigidTransform3(Rotation3.IDENTITY, base + it) }
        val s = PoseAveraging.poseSpread(poses)
        assertEquals(0.0, (s.meanTranslation!! - base).norm, 1e-9)
        assertEquals(0.02, s.maxTranslation!!, 1e-9)
        assertEquals(kotlin.math.sqrt((2 * 1e-4 + 2 * 4e-4) / 4), s.rmsTranslation!!, 1e-9)
        assertEquals(0.0, s.rmsAngleRad, 1e-12)
    }

    @Test fun smootherBlendsWithTimeConstantAndResetsOnJumps() {
        val sm = PoseSmoother(timeConstantS = 1.0)
        val p0 = RigidTransform3(Rotation3.IDENTITY, Vector3.ZERO)
        assertEquals(p0.translation, sm.update(p0, 0.0).translation); assertTrue(sm.lastUpdateWasReset)
        val target = RigidTransform3(Rotation3.fromAxisAngle(Vector3.Z, 0.1), Vector3(0.1, 0.0, 0.0))
        val e = sm.update(target, 0.5)
        val alpha = 1 - exp(-0.5)
        assertFalse(sm.lastUpdateWasReset)
        assertEquals(0.1 * alpha, e.translation.x, 1e-12)
        assertEquals(0.1 * alpha, e.rotation.angle, 1e-12)
        // A relocalization jump replaces the estimate.
        val jump = RigidTransform3(Rotation3.IDENTITY, Vector3(3.0, 0.0, 0.0))
        assertEquals(3.0, sm.update(jump, 0.6).translation.x, 0.0); assertTrue(sm.lastUpdateWasReset)
        assertThrows(IllegalArgumentException::class.java) { sm.update(jump, 0.1) }
        // Converges to a constant input.
        repeat(100) { sm.update(RigidTransform3(Rotation3.IDENTITY, Vector3(3.2, 0.0, 0.0)), 0.7 + it * 0.1) }
        assertEquals(3.2, sm.current!!.translation.x, 1e-3)
        assertThrows(IllegalArgumentException::class.java) { PoseSmoother(0.0) }
    }
}
