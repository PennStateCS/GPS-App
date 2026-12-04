package io.github.pennstatecs.geokit.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.random.Random

class Transform3Test {
    private val r = Random(77)
    private fun v() = Vector3(r.nextDouble(-50.0, 50.0), r.nextDouble(-50.0, 50.0), r.nextDouble(-50.0, 50.0))
    private fun rot() = Rotation3.fromAxisAngle(v(), r.nextDouble(0.0, PI))
    private fun assertVector(e: Vector3, a: Vector3, tol: Double) {
        assertEquals(e.x, a.x, tol); assertEquals(e.y, a.y, tol); assertEquals(e.z, a.z, tol)
    }

    @Test fun rigidInverseCompositionAndRelative() {
        repeat(100) {
            val a = RigidTransform3(rot(), v()); val b = RigidTransform3(rot(), v()); val p = v()
            assertVector(p, a.inverse().applyPoint(a.applyPoint(p)), 1e-12)
            assertVector(a.applyPoint(b.applyPoint(p)), (a * b).applyPoint(p), 1e-11)
            // relative(a, b) maps frame-A coordinates to frame-B coordinates.
            assertVector(b.inverse().applyPoint(a.applyPoint(p)), RigidTransform3.relative(a, b).applyPoint(p), 1e-11)
            // Vectors ignore translation; distances are preserved.
            val d = v()
            assertVector(a.applyPoint(p + d) - a.applyPoint(p), a.applyVector(d), 1e-11)
            assertEquals(d.norm, a.applyVector(d).norm, 1e-12)
        }
    }

    @Test fun homogeneousLayoutsRoundTrip() {
        val t = RigidTransform3(rot(), Vector3(1.0, 2.0, 3.0))
        val row = t.homogeneousRowMajor(); val col = t.homogeneousColumnMajor()
        assertEquals(1.0, row[3], 0.0); assertEquals(2.0, row[7], 0.0); assertEquals(3.0, row[11], 0.0)
        assertEquals(1.0, col[12], 0.0); assertEquals(2.0, col[13], 0.0); assertEquals(3.0, col[14], 0.0)
        val p = Vector3(4.0, -5.0, 6.0)
        val viaMatrix = Vector3((0..2).sumOf { row[it] * listOf(p.x, p.y, p.z)[it] } + row[3],
            (0..2).sumOf { row[4 + it] * listOf(p.x, p.y, p.z)[it] } + row[7],
            (0..2).sumOf { row[8 + it] * listOf(p.x, p.y, p.z)[it] } + row[11])
        assertVector(t.applyPoint(p), viaMatrix, 1e-12)
        assertTrue(RigidTransform3.fromHomogeneousRowMajor(row).rotation.isClose(t.rotation, 1e-15))
        assertVector(t.translation, RigidTransform3.fromHomogeneousColumnMajor(col).translation, 0.0)
        val projective = row.copyOf().also { it[14] = 0.5 }
        assertThrows(IllegalArgumentException::class.java) { RigidTransform3.fromHomogeneousRowMajor(projective) }
    }

    @Test fun rebasingKeepsLargeCoordinatesAccurate() {
        // UTM-like magnitudes: a 1e-6 rad rotation about a site 4.5e6 m from the frame origin.
        val origin = Vector3(500_000.0, 4_500_000.0, 300.0)
        val t = RigidTransform3(Rotation3.fromAxisAngle(Vector3.Z, 1e-6), Vector3(0.12, -0.08, 0.03))
        val local = t.rebased(origin, origin)
        repeat(50) {
            val offset = Vector3(r.nextDouble(-100.0, 100.0), r.nextDouble(-100.0, 100.0), r.nextDouble(-5.0, 5.0))
            val direct = t.applyPoint(origin + offset) - origin
            assertVector(direct, local.applyPoint(offset), 1e-8)
        }
    }

    @Test fun similarityInverseCompositionAndNormals() {
        repeat(100) {
            val a = SimilarityTransform3(r.nextDouble(0.5, 2.0), rot(), v())
            val b = SimilarityTransform3(r.nextDouble(0.5, 2.0), rot(), v())
            val p = v()
            assertVector(p, a.inverse().applyPoint(a.applyPoint(p)), 1e-10)
            assertVector(a.applyPoint(b.applyPoint(p)), (a * b).applyPoint(p), 1e-10)
            val d = v()
            assertEquals(a.scale * d.norm, a.applyVector(d).norm, 1e-10)
        }
        assertEquals(250.0, SimilarityTransform3(1.00025, Rotation3.IDENTITY, Vector3.ZERO).scalePpm, 1e-9)
        assertThrows(IllegalArgumentException::class.java) { SimilarityTransform3(0.0, Rotation3.IDENTITY, Vector3.ZERO) }
        assertThrows(IllegalArgumentException::class.java) { SimilarityTransform3(Double.NaN, Rotation3.IDENTITY, Vector3.ZERO) }
    }

    @Test fun normalTransformFollowsTransformedTriangles() {
        repeat(100) {
            val a = DoubleArray(9) { r.nextDouble(-2.0, 2.0) }
            val p0 = v(); val p1 = v(); val p2 = v()
            fun map(p: Vector3) = Vector3(a[0] * p.x + a[1] * p.y + a[2] * p.z, a[3] * p.x + a[4] * p.y + a[5] * p.z,
                a[6] * p.x + a[7] * p.y + a[8] * p.z)
            val n = (p1 - p0) cross (p2 - p0)
            val expected = ((map(p1) - map(p0)) cross (map(p2) - map(p0))).unit()
            val got = NormalTransform.apply(a, n) ?: return@repeat
            assertVector(expected, got, 1e-9)
        }
        // Non-uniform scale: the transformed normal stays perpendicular to transformed tangents, unlike A·n.
        val stretch = doubleArrayOf(3.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val n = NormalTransform.apply(stretch, Vector3(1.0, 1.0, 0.0).unit())!!
        val tangent = Vector3(3.0, -1.0, 0.0)  // A·(1, −1, 0)
        assertEquals(0.0, n dot tangent, 1e-15)
        assertNull(NormalTransform.apply(DoubleArray(9), Vector3.Z))
    }

    @Test fun vectorBasics() {
        assertEquals(5e300, Vector3(3e300, 4e300, 0.0).norm, 1e286)  // no overflow
        assertEquals(5e-300, Vector3(3e-300, 4e-300, 0.0).norm, 1e-314)
        assertThrows(IllegalArgumentException::class.java) { Vector3.ZERO.unit() }
        assertThrows(IllegalArgumentException::class.java) { Vector3(Double.POSITIVE_INFINITY, 0.0, 0.0) }
        assertEquals(Vector3.Z, Vector3.X cross Vector3.Y)
    }
}
