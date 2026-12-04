package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class Rotation3Test {
    private val r = Random(20261204)

    private fun randomAxis(): Vector3 {
        while (true) {
            val v = Vector3(r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0))
            if (v.norm in 0.1..1.0) return v.unit()
        }
    }
    private fun randomRotation() = Rotation3.fromAxisAngle(randomAxis(), r.nextDouble(0.0, PI))
    private fun assertVector(e: Vector3, a: Vector3, tol: Double) {
        assertEquals(e.x, a.x, tol); assertEquals(e.y, a.y, tol); assertEquals(e.z, a.z, tol)
    }
    /** Independent reference: Rodrigues' formula. */
    private fun rodrigues(axis: Vector3, angle: Double, v: Vector3): Vector3 =
        v * cos(angle) + (axis cross v) * sin(angle) + axis * ((axis dot v) * (1 - cos(angle)))

    @Test fun applyMatchesRodriguesAndMatrix() {
        repeat(200) {
            val axis = randomAxis(); val angle = r.nextDouble(-2 * PI, 2 * PI)
            val q = Rotation3.fromAxisAngle(axis, angle)
            val v = Vector3(r.nextDouble(-10.0, 10.0), r.nextDouble(-10.0, 10.0), r.nextDouble(-10.0, 10.0))
            assertVector(rodrigues(axis, angle, v), q.apply(v), 1e-12)
            val m = q.matrixRowMajor()
            assertVector(Vector3(m[0] * v.x + m[1] * v.y + m[2] * v.z, m[3] * v.x + m[4] * v.y + m[5] * v.z,
                m[6] * v.x + m[7] * v.y + m[8] * v.z), q.apply(v), 1e-12)
            val c = q.matrixColumnMajor()
            for (i in 0..2) for (j in 0..2) assertEquals(m[i * 3 + j], c[j * 3 + i], 0.0)
        }
        // Right-hand rule: +90° about +Z takes +X to +Y.
        assertVector(Vector3.Y, Rotation3.about(Axis.Z, PI / 2).apply(Vector3.X), 1e-15)
        assertVector(Vector3.Z, Rotation3.about(Axis.X, PI / 2).apply(Vector3.Y), 1e-15)
        assertVector(Vector3.X, Rotation3.about(Axis.Y, PI / 2).apply(Vector3.Z), 1e-15)
    }

    @Test fun compositionInverseAndCanonicalForm() {
        repeat(100) {
            val a = randomRotation(); val b = randomRotation(); val c = randomRotation()
            val v = Vector3(1.0, -2.0, 3.0)
            assertVector(a.apply(b.apply(v)), (a * b).apply(v), 1e-12)
            assertTrue(((a * b) * c).isClose(a * (b * c), 1e-12))
            assertTrue((a * a.inverse()).isClose(Rotation3.IDENTITY, 1e-15))
            assertTrue((a * b).w >= 0.0)
        }
        assertEquals(Rotation3.fromQuaternion(1.0, 2.0, 3.0, 4.0), Rotation3.fromQuaternion(-2.0, -4.0, -6.0, -8.0))
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromQuaternion(0.0, 0.0, 0.0, 0.0) }
        // Unnormalized input: matrix and apply use the normalized quaternion.
        val big = Rotation3.fromQuaternion(3.0, 0.0, 0.0, 4.0)
        assertEquals(1.0, big.apply(Vector3.X).norm, 1e-15)
        assertTrue(Rotation3.fromMatrixRowMajor(big.matrixRowMajor()).isClose(big, 1e-15))
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromQuaternion(Double.NaN, 0.0, 0.0, 1.0) }
    }

    @Test fun matrixRoundTripCoversEveryShepperdBranchIncludingHalfTurns() {
        val cases = (0 until 300).map { randomRotation() } +
            listOf(Vector3.X, Vector3.Y, Vector3.Z, Vector3(1.0, 1.0, 0.0), Vector3(-1.0, 2.0, 3.0)).flatMap { axis ->
                listOf(0.0, 1e-12, 1e-6, PI - 1e-9, PI, -PI / 2).map { Rotation3.fromAxisAngle(axis, it) } }
        for (q in cases) {
            val back = Rotation3.fromMatrixRowMajor(q.matrixRowMajor())
            assertTrue("$q -> $back", back.isClose(q, 1e-12))
            assertTrue(Rotation3.fromMatrixColumnMajor(q.matrixColumnMajor()).isClose(q, 1e-12))
        }
    }

    @Test fun matrixValidationRejectsReflectionsAndScale() {
        val reflect = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, -1.0)
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromMatrixRowMajor(reflect) }
        val scaled = Rotation3.about(Axis.Z, 0.3).matrixRowMajor().map { it * 1.001 }.toDoubleArray()
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromMatrixRowMajor(scaled) }
        val nearly = Rotation3.about(Axis.Z, 0.3).matrixRowMajor().also { it[0] += 1e-12 }
        assertNotNull(Rotation3.fromMatrixRowMajor(nearly))
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromMatrixRowMajor(nearly, tolerance = 1e-14) }
    }

    @Test fun axisAngleIsAccurateNearZeroAndNearHalfTurn() {
        for (angle in listOf(1e-15, 1e-10, 1e-5, 1.0, PI - 1e-6, PI - 1e-12, PI)) {
            val axis = randomAxis()
            val q = Rotation3.fromAxisAngle(axis, angle)
            assertEquals(angle, q.angle, 1e-15 + 4e-16 * angle)
            val rv = q.rotationVector()
            assertVector(axis * angle, rv, 1e-15 + 1e-15 * angle)
            assertTrue(Rotation3.fromRotationVector(rv).isClose(q, 1e-15))
        }
        assertNull(Rotation3.IDENTITY.axis())
        assertEquals(Vector3.ZERO, Rotation3.IDENTITY.rotationVector())
        // Negative angles fold into [0, π] with the axis reversed.
        val q = Rotation3.fromAxisAngle(Vector3.Z, -0.4)
        assertEquals(0.4, q.angle, 1e-15); assertVector(-Vector3.Z, q.axis()!!, 1e-15)
    }

    @Test fun eulerRoundTripsForAllTwelveTaitBryanSequences() {
        val orders = listOf(listOf(Axis.X, Axis.Y, Axis.Z), listOf(Axis.X, Axis.Z, Axis.Y), listOf(Axis.Y, Axis.X, Axis.Z),
            listOf(Axis.Y, Axis.Z, Axis.X), listOf(Axis.Z, Axis.X, Axis.Y), listOf(Axis.Z, Axis.Y, Axis.X))
        for (o in orders) for (intrinsic in listOf(true, false)) {
            val seq = EulerSequence(o[0], o[1], o[2], intrinsic)
            repeat(100) {
                val a = r.nextDouble(-PI, PI); val b = r.nextDouble(-PI / 2 + 1e-3, PI / 2 - 1e-3); val c = r.nextDouble(-PI, PI)
                val q = Rotation3.fromEuler(seq, a, b, c)
                val e = q.toEuler(seq)
                assertFalse(e.gimbalLock)
                assertEquals("$seq a", 0.0, wrap(e.first - a), 1e-9)
                assertEquals("$seq b", b, e.second, 1e-9)
                assertEquals("$seq c", 0.0, wrap(e.third - c), 1e-9)
            }
            // Gimbal lock: angles are not unique but the rotation is reproduced.
            for (b in listOf(PI / 2, -PI / 2)) {
                val q = Rotation3.fromEuler(seq, 0.7, b, -0.2)
                val e = q.toEuler(seq)
                assertTrue("$seq lock", e.gimbalLock)
                assertTrue("$seq lock rotation", Rotation3.fromEuler(seq, e.first, e.second, e.third).isClose(q, 1e-9))
            }
        }
    }

    @Test fun yawPitchRollMatchesExplicitMatrixProductAndExtrinsicEquivalence() {
        val yaw = 0.3; val pitch = -0.2; val roll = 0.9
        val q = Rotation3.fromEuler(EulerSequence.YAW_PITCH_ROLL, yaw, pitch, roll)
        fun rz(a: Double) = doubleArrayOf(cos(a), -sin(a), 0.0, sin(a), cos(a), 0.0, 0.0, 0.0, 1.0)
        fun ry(a: Double) = doubleArrayOf(cos(a), 0.0, sin(a), 0.0, 1.0, 0.0, -sin(a), 0.0, cos(a))
        fun rx(a: Double) = doubleArrayOf(1.0, 0.0, 0.0, 0.0, cos(a), -sin(a), 0.0, sin(a), cos(a))
        fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { k -> (0..2).sumOf { a[(k / 3) * 3 + it] * b[it * 3 + k % 3] } }
        val expected = mul(mul(rz(yaw), ry(pitch)), rx(roll))
        val m = q.matrixRowMajor()
        for (k in 0 until 9) assertEquals(expected[k], m[k], 1e-15)
        val extrinsic = Rotation3.fromEuler(EulerSequence(Axis.X, Axis.Y, Axis.Z, intrinsic = false), roll, pitch, yaw)
        assertTrue(extrinsic.isClose(q, 1e-15))
    }

    @Test fun angularDistanceAndSlerp() {
        repeat(100) {
            val a = randomRotation(); val axis = randomAxis(); val theta = r.nextDouble(0.0, PI - 1e-6)
            val b = a * Rotation3.fromAxisAngle(axis, theta)
            assertEquals(theta, a.angleTo(b), 1e-12)
            assertTrue(a.slerp(b, 0.0).isClose(a, 1e-14)); assertTrue(a.slerp(b, 1.0).isClose(b, 1e-12))
            for (t in listOf(0.25, 0.5, 0.8)) {
                val s = a.slerp(b, t)
                assertEquals(t * theta, a.angleTo(s), 1e-12)
                assertEquals((1 - t) * theta, s.angleTo(b), 1e-12)
            }
        }
        // Tiny differences resolve to the rounding of the composed quaternions (~1e-16 absolute), not to zero or NaN.
        val a = randomRotation(); val b = a * Rotation3.fromAxisAngle(Vector3.Z, 1e-11)
        assertEquals(1e-11, a.angleTo(b), 1e-15)
        assertEquals(0.5e-11, a.angleTo(a.slerp(b, 0.5)), 1e-15)
        // From the identity there is no composition rounding, so relative accuracy is kept.
        assertEquals(1e-11, Rotation3.IDENTITY.angleTo(Rotation3.fromAxisAngle(Vector3.Z, 1e-11)), 1e-26)
        // Shortest path: q and −q are the same rotation, interpolation never takes the long way.
        val near = Rotation3.fromAxisAngle(Vector3.X, PI - 0.01)
        assertEquals((PI - 0.01) / 2, Rotation3.IDENTITY.angleTo(Rotation3.IDENTITY.slerp(near, 0.5)), 1e-12)
    }

    @Test fun betweenDirections() {
        repeat(100) {
            val a = randomAxis(); val b = randomAxis()
            val q = Rotation3.between(a * 3.0, b * 0.5)
            assertVector(b, q.apply(a), 1e-12)
            assertEquals(kotlin.math.acos((a dot b).coerceIn(-1.0, 1.0)), q.angle, 1e-7)
        }
        val q = Rotation3.between(Vector3.Z, -Vector3.Z)
        assertVector(-Vector3.Z, q.apply(Vector3.Z), 1e-15)
        assertEquals(PI, q.angle, 1e-15)
        assertTrue(Rotation3.between(Vector3.X, Vector3.X).isClose(Rotation3.IDENTITY, 0.0))
    }

    private fun wrap(a: Double): Double { var x = a % (2 * PI); if (x > PI) x -= 2 * PI; if (x < -PI) x += 2 * PI; return x }
}
