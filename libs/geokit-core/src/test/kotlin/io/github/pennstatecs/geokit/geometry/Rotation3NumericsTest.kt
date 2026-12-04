package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class Rotation3NumericsTest {
    private val r = Random(99)
    private fun randomUnit(): Vector3 {
        while (true) {
            val v = Vector3(r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0))
            if (v.norm in 0.2..1.0) return v.unit()
        }
    }
    private fun perpendicular(a: Vector3): Vector3 = (a cross randomUnit()).unit()

    @Test fun betweenIsAccurateForNearlyOppositeDirections() {
        for (sep in doubleArrayOf(1e-1, 1e-3, 1e-6, 1e-9, 1e-12, 1e-15)) repeat(50) {
            val a = randomUnit()
            // b is exactly sep radians short of opposite to a (constructed in closed form, not by rotation).
            val u = perpendicular(a)
            val b = a * cos(PI - sep) + u * sin(PI - sep)
            val q = Rotation3.between(a, b)
            assertEquals("sep $sep", 0.0, (q.apply(a) - b).norm, 4e-16 * 8)
            assertEquals(PI - sep, q.angle, 1e-15 + 1e-15 * sep)
        }
    }

    @Test fun betweenIsAccurateForNearlyParallelDirections() {
        for (sep in doubleArrayOf(1e-3, 1e-8, 1e-12, 1e-15)) repeat(50) {
            val a = randomUnit(); val u = perpendicular(a)
            val b = a * cos(sep) + u * sin(sep)
            val q = Rotation3.between(a, b)
            assertEquals(0.0, (q.apply(a) - b).norm, 4e-15)
            assertEquals(sep, q.angle, 1e-15 * (1 + sep * 1e3))
        }
        assertEquals(Rotation3.IDENTITY, Rotation3.between(Vector3(2.0, 3.0, 4.0), Vector3(4.0, 6.0, 8.0)))
    }

    @Test fun exactlyOppositeDirectionsAreDeterministic() {
        repeat(100) {
            val a = randomUnit()
            val q = Rotation3.between(a, -a)
            assertEquals(0.0, (q.apply(a) + a).norm, 1e-15)
            assertEquals(PI, q.angle, 1e-15)
            assertEquals(q, Rotation3.between(a, -a))                         // deterministic for identical input
            // Scaled input may no longer be exactly opposite after normalization; the axis is then set by a rounding-level
            // cross product (the problem is ill-posed there), but the mapping is still exact to rounding.
            val scaled = Rotation3.between(a * 7.0, -a * 0.1)
            assertEquals(0.0, (scaled.apply(a) + a).norm, 1e-15)
        }
        // Documented choice: Z → −Z turns about Z × X = +Y.
        val q = Rotation3.between(Vector3.Z, -Vector3.Z)
        assertEquals(0.0, (q.axis()!! - Vector3.Y).norm, 1e-15)
    }

    @Test fun extremeQuaternionAndVectorMagnitudes() {
        val ref = Rotation3.fromQuaternion(1.0, 2.0, -3.0, 0.5)
        for (s in doubleArrayOf(1e-320, 1e-300, 1e-150, 1e150, 1e300, 1.7e308 / 3)) {
            val q = Rotation3.fromQuaternion(1.0 * s, 2.0 * s, -3.0 * s, 0.5 * s)
            assertTrue("scale $s", q.isClose(ref, 1e-15 * if (s < 1e-300) 1e6 else 1.0))
            assertEquals(1.0, q.w * q.w + q.x * q.x + q.y * q.y + q.z * q.z, 4e-16)
        }
        // Mixed scale: the tiny component is negligible but the result is still a unit quaternion.
        val mixed = Rotation3.fromQuaternion(1e300, 1e-300, 0.0, 0.0)
        assertEquals(Rotation3.IDENTITY, mixed)
        for (v in listOf(Vector3(1e-320, 0.0, 0.0), Vector3(1.7e308, 1.7e308, 1.7e308), Vector3(3e-310, -4e-310, 0.0))) {
            assertEquals(1.0, v.unit().norm, 4e-16)
        }
        assertEquals(0.6, Vector3(3e-310, -4e-310, 0.0).unit().x, 1e-15)
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromQuaternion(0.0, 0.0, 0.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { Rotation3.fromQuaternion(Double.MAX_VALUE, Double.POSITIVE_INFINITY, 0.0, 0.0) }
    }

    @Test fun canonicalFormForHalfTurnsAndSignedZero() {
        // Half turns: w = 0, so q and −q both have w ≥ 0; the canonical form must still pick one.
        val a = Rotation3.fromQuaternion(0.0, 0.0, 1.0, 0.0)
        val b = Rotation3.fromQuaternion(-0.0, -0.0, -1.0, -0.0)
        assertEquals(a, b); assertEquals(a.hashCode(), b.hashCode())
        assertEquals(Rotation3.fromQuaternion(0.0, -1.0, 1.0, 0.0), Rotation3.fromQuaternion(0.0, 1.0, -1.0, 0.0))
        // fromAxisAngle(±X, π) has w = cos(π/2) = 6e-17, not 0: two rotations 2e-16 rad apart. equals() is exact
        // component equality; numerical comparison uses isClose.
        assertTrue(Rotation3.fromAxisAngle(Vector3.X, PI).isClose(Rotation3.fromAxisAngle(-Vector3.X, PI), 1e-15))
        // Signed zero never leaks into components.
        val z = Rotation3.fromQuaternion(1.0, -0.0, 0.0, -0.0)
        assertEquals(0.0, z.x, 0.0); assertTrue(1.0 / z.x > 0); assertTrue(1.0 / z.z > 0)
        assertEquals(Rotation3.IDENTITY, z); assertEquals(Rotation3.IDENTITY.hashCode(), z.hashCode())
        assertEquals("Rotation3(w=1.0, x=0.0, y=0.0, z=0.0)", z.toString())
        assertNotEquals(Rotation3.about(Axis.Z, 0.1), Rotation3.about(Axis.Z, -0.1))
    }

    @Test fun longCompositionChainsStayOrthonormal() {
        var q = Rotation3.IDENTITY
        val steps = (0 until 10_000).map { Rotation3.fromAxisAngle(randomUnit(), r.nextDouble(0.0, PI)) }
        for (s in steps) q = s * q
        val m = q.matrixRowMajor()
        for (i in 0..2) for (j in 0..2) {
            val dot = (0..2).sumOf { m[it * 3 + i] * m[it * 3 + j] }
            assertEquals(if (i == j) 1.0 else 0.0, dot, 1e-14)
        }
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        assertEquals(1.0, det, 1e-14)
        // Undo the chain: inverse steps in reverse order return to the identity.
        for (s in steps.asReversed()) q = s.inverse() * q
        assertTrue(q.isClose(Rotation3.IDENTITY, 1e-11))
    }

    @Test fun nearGimbalLockReproducesRotation() {
        for (eps in doubleArrayOf(1e-3, 1e-6, 1e-9, 1e-12)) for (sign in doubleArrayOf(1.0, -1.0)) {
            val q = Rotation3.fromEuler(EulerSequence.YAW_PITCH_ROLL, 0.4, sign * (PI / 2 - eps), -0.7)
            val e = q.toEuler(EulerSequence.YAW_PITCH_ROLL)
            assertTrue("eps $eps", Rotation3.fromEuler(EulerSequence.YAW_PITCH_ROLL, e.first, e.second, e.third).isClose(q, 4e-15))
            assertTrue(abs(e.second) <= PI / 2)
        }
    }

    @Test fun rigidChainRoundTripAtLargeCoordinates() {
        val origin = Vector3(500_000.0, 4_500_000.0, 300.0)
        val chain = (0 until 100).map { RigidTransform3(Rotation3.fromAxisAngle(randomUnit(), r.nextDouble(0.0, 0.01)), Vector3(r.nextDouble(-1.0, 1.0), r.nextDouble(-1.0, 1.0), 0.0)) }
        var p = origin
        for (t in chain) p = t.applyPoint(p)
        for (t in chain.asReversed()) p = t.inverse().applyPoint(p)
        assertEquals(0.0, (p - origin).norm, 1e-6)
    }
}
