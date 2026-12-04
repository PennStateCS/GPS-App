package io.github.pennstatecs.geokit.tracking

import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Simulated trajectory of a nominally fixed anchor: velocity drift, yaw drift, Gaussian jitter, optional events. */
private class Sim(val seed: Int, val dt: Double = 0.1, val noiseM: Double = 0.001) {
    private val r = Random(seed)
    private fun gauss(): Double { var s = 0.0; repeat(12) { s += r.nextDouble() }; return s - 6.0 }
    fun poses(n: Int, velocity: (Double) -> Vector3, yawRateDegPerS: Double = 0.0, offset: (Int) -> Vector3 = { Vector3.ZERO },
              segment: (Int) -> Int = { 0 }, time: (Int) -> Double = { it * dt }): List<TimedPose> {
        var pos = Vector3(1.0, 2.0, 0.5)
        var prevT = time(0)
        return (0 until n).map { i ->
            val t = time(i)
            pos += velocity(t) * (t - prevT); prevT = t
            val jitter = Vector3(gauss(), gauss(), gauss()) * noiseM
            val rot = Rotation3.fromAxisAngle(Vector3.Z, Math.toRadians(yawRateDegPerS * t))
            TimedPose(t, RigidTransform3(rot, pos + jitter + offset(i)), segment(i))
        }
    }
}

class DriftDiagnosticsTest {
    @Test fun constantDriftRateIsRecoveredWithoutFalseEvents() {
        for (seed in 1..5) {
            val poses = Sim(seed).poses(600, { Vector3(0.002, -0.001, 0.0) }, yawRateDegPerS = 0.05)
            val r = DriftDiagnostics.analyze(poses)
            assertTrue("seed $seed events ${r.events.map { it.kind }}", r.events.isEmpty())
            val run = r.runs.single()
            assertEquals(Math.sqrt(5.0) * 1e-3, run.translationRateMPerS!!, 2e-5)
            assertEquals(0.05, run.rotationRateDegPerS!!, 1e-9)
            assertEquals(0.001 * Math.sqrt(3.0), run.residualRmsM!!, 2e-4)
        }
    }

    @Test fun jumpResetAndGapSplitRuns() {
        val sim = Sim(7)
        val poses = sim.poses(300, { Vector3.ZERO }, offset = { if (it >= 100) Vector3(0.12, 0.0, 0.0) else Vector3.ZERO },
            segment = { if (it >= 200) 1 else 0 }, time = { if (it >= 250) it * 0.1 + 5.0 else it * 0.1 })
        val r = DriftDiagnostics.analyze(poses)
        assertEquals(listOf(DriftEventKind.JUMP to 100, DriftEventKind.DECLARED_RESET to 200, DriftEventKind.GAP to 250),
            r.events.map { it.kind to it.index })
        assertEquals(0.12, r.events.first().stepTranslationM, 0.01)
        assertEquals(listOf(0 to 99, 100 to 199, 200 to 249, 250 to 299), r.runs.map { it.startIndex to it.endIndex })
        // Rolling windows never cross a run boundary.
        assertEquals(1, r.rolling[100].windowCount)
    }

    @Test fun rotationJump() {
        val poses = (0 until 50).map { i -> TimedPose(i * 0.1, RigidTransform3(Rotation3.fromAxisAngle(Vector3.Y, if (i >= 20) Math.toRadians(3.0) else 0.0), Vector3.ZERO)) }
        val e = DriftDiagnostics.analyze(poses).events.single()
        assertEquals(DriftEventKind.JUMP, e.kind); assertEquals(3.0, e.stepRotationDeg, 1e-9)
    }

    @Test fun changeInDriftRateIsLocated() {
        // Stationary for 30 s, then 1 cm/s drift.
        var detected = 0
        for (seed in 1..5) {
            val poses = Sim(seed).poses(600, { t -> if (t >= 30.0) Vector3(0.01, 0.0, 0.0) else Vector3.ZERO })
            val r = DriftDiagnostics.analyze(poses)
            val cp = r.events(DriftEventKind.CHANGE_POINT)
            if (cp.size == 1 && kotlin.math.abs(cp[0].timeS - 30.0) <= 1.0) detected++
            assertEquals(cp.size + 1, r.runs.size)
        }
        assertEquals(5, detected)
        val runs = DriftDiagnostics.analyze(Sim(1).poses(600, { t -> if (t >= 30.0) Vector3(0.01, 0.0, 0.0) else Vector3.ZERO })).runs
        assertEquals(0.0, runs[0].translationRateMPerS!!, 2e-4); assertEquals(0.01, runs[1].translationRateMPerS!!, 2e-4)
    }

    @Test fun exactLineHasNoChangePointAndRollingRate() {
        val poses = (0 until 100).map { TimedPose(it * 0.5, RigidTransform3(Rotation3.IDENTITY, Vector3(it * 0.5 * 0.004, 0.0, 0.0))) }
        val r = DriftDiagnostics.analyze(poses, DriftThresholds(windowS = 5.0))
        assertTrue(r.events.isEmpty())
        assertEquals(0.004, r.rolling.last().translationRateMPerS!!, 1e-15)
        assertEquals(11, r.rolling.last().windowCount)
        assertEquals(1, r.rolling.first().windowCount); assertEquals(null, r.rolling.first().translationRateMPerS)
        assertEquals(0.0, r.runs.single().residualRmsM!!, 1e-15)
    }

    @Test fun invalidInputs() {
        val p = TimedPose(1.0, RigidTransform3.IDENTITY)
        assertThrows(IllegalArgumentException::class.java) { DriftDiagnostics.analyze(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { DriftDiagnostics.analyze(listOf(p, TimedPose(1.0, RigidTransform3.IDENTITY))) }
        assertThrows(IllegalArgumentException::class.java) { TimedPose(Double.NaN, RigidTransform3.IDENTITY) }
        assertThrows(IllegalArgumentException::class.java) { DriftThresholds(jumpTranslationM = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { DriftThresholds(minChangePointSegment = 2) }
        val single = DriftDiagnostics.analyze(listOf(p))
        assertEquals(null, single.runs.single().translationRateMPerS); assertEquals(1, single.rolling.size)
    }
}
