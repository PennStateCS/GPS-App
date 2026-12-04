package io.github.pennstatecs.geokit.ar.projection

import io.github.pennstatecs.geokit.ar.frame.ArFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class ScreenRayTest {
    private val w = 1080; private val h = 1920

    /** OpenGL perspective (column-major) with an optional principal-point offset. */
    private fun perspective(fovYDeg: Double, aspect: Double, p8: Float = 0f, p9: Float = 0f, near: Float = 0.1f, far: Float = 100f): FloatArray {
        val f = (1.0 / kotlin.math.tan(Math.toRadians(fovYDeg) / 2)).toFloat()
        return FloatArray(16).also {
            it[0] = f / aspect.toFloat(); it[5] = f; it[8] = p8; it[9] = p9
            it[10] = -(far + near) / (far - near); it[11] = -1f; it[14] = -2f * far * near / (far - near)
        }
    }

    /** World→camera matrix for a camera at [c] turned [yawDeg] about +Y then pitched [pitchDeg] about its x axis. */
    private fun view(c: FloatArray, yawDeg: Double, pitchDeg: Double): FloatArray {
        val y = Math.toRadians(yawDeg); val p = Math.toRadians(pitchDeg)
        // Camera→world rotation R = Ry(yaw)·Rx(pitch), columns are the camera axes in world.
        val ry = arrayOf(doubleArrayOf(cos(y), 0.0, sin(y)), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(-sin(y), 0.0, cos(y)))
        val rx = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, cos(p), -sin(p)), doubleArrayOf(0.0, sin(p), cos(p)))
        val r = Array(3) { i -> DoubleArray(3) { j -> (0..2).sumOf { k -> ry[i][k] * rx[k][j] } } }
        val v = FloatArray(16)
        for (i in 0..2) for (j in 0..2) v[j * 4 + i] = r[j][i].toFloat()   // Rᵀ
        for (i in 0..2) v[12 + i] = -(0..2).sumOf { k -> r[k][i] * c[k] }.toFloat()
        v[15] = 1f
        return v
    }

    @Test fun inverseAndCameraPosition() {
        val r = Random(5)
        repeat(50) {
            val m = FloatArray(16) { r.nextDouble(-3.0, 3.0).toFloat() }.also { for (k in 0..3) it[k * 5] += 6f }
            val inv = assertNotNullValue(ArFrames.invert(m))
            val product = ArFrames.multiplyMM(m, inv)
            for (k in 0 until 16) assertEquals(if (k % 5 == 0) 1f else 0f, product[k], 2e-5f)
        }
        assertNull(ArFrames.invert(FloatArray(16)))
        assertNull(ArFrames.invert(FloatArray(16) { 1f }))
        assertNull(ArFrames.invert(ArFrames.identity().also { it[3] = Float.NaN }))
        val c = floatArrayOf(1.5f, 2f, -3f)
        val position = ArFrames.cameraPosition(view(c, 37.0, -12.0))
        for (k in 0..2) assertEquals(c[k], position[k], 1e-5f)
    }

    @Test fun rayPassesThroughTheProjectedPoint() {
        val r = Random(9)
        repeat(40) {
            val c = floatArrayOf(r.nextDouble(-5.0, 5.0).toFloat(), r.nextDouble(0.5, 2.0).toFloat(), r.nextDouble(-5.0, 5.0).toFloat())
            val v = view(c, r.nextDouble(-180.0, 180.0), r.nextDouble(-40.0, 40.0))
            val p = perspective(60.0, w.toDouble() / h, r.nextDouble(-0.05, 0.05).toFloat(), r.nextDouble(-0.05, 0.05).toFloat())
            val inv = ArFrames.invert(v)!!
            // A world point in front of the camera: camera-space (x, y, −z) mapped to world.
            val world = ArFrames.transformPoint(inv, r.nextDouble(-1.0, 1.0).toFloat(), r.nextDouble(-1.0, 1.0).toFloat(),
                -r.nextDouble(2.0, 20.0).toFloat())
            val vp = ArFrames.multiplyMM(p, v)
            val screen = projectToScreen(floatArrayOf(world[0], world[1], world[2], 1f), vp, w, h) ?: return@repeat
            val ray = assertNotNullValue(screenRay(v, p, screen.sx, screen.sy, w, h))
            val o = ray.origin(); val d = ray.direction()
            assertEquals(1.0, sqrt(d.sumOf { it * it }), 1e-12)
            for (k in 0..2) assertEquals(c[k].toDouble(), o[k], 1e-5)
            // Distance from the world point to the ray, relative to its range.
            val q = DoubleArray(3) { world[it] - o[it] }
            val t = (0..2).sumOf { q[it] * d[it] }
            val miss = sqrt((0..2).sumOf { (q[it] - t * d[it]).let { e -> e * e } })
            assertTrue("miss $miss at range $t", t > 0 && miss < 1e-4 * t)
        }
    }

    @Test fun centrePixelLooksAlongTheCameraAxis() {
        val v = view(floatArrayOf(0f, 1.6f, 0f), 90.0, 0.0)
        val ray = screenRay(v, perspective(60.0, w.toDouble() / h), w / 2f, h / 2f, w, h)!!
        // Yaw +90° about +Y turns the camera's −Z view direction to −X.
        val d = ray.direction()
        assertEquals(-1.0, d[0], 1e-6); assertEquals(0.0, d[1], 1e-6); assertEquals(0.0, d[2], 1e-6)
        assertNull(screenRay(v, perspective(60.0, 1.0), 1f, 1f, 0, h))
        assertNull(screenRay(v, FloatArray(16), 1f, 1f, w, h))
    }

    @Test fun boxProjection() {
        val v = view(floatArrayOf(0f, 0f, 0f), 0.0, 0.0)
        val vp = ArFrames.multiplyMM(perspective(60.0, w.toDouble() / h), v)
        val ahead = projectBoxToScreen(floatArrayOf(-0.5f, -0.5f, -6f, 0.5f, 0.5f, -5f), vp, w, h)!!
        assertFalse(ahead.behindCamera)
        assertTrue(ahead.contains(w / 2f, h / 2f))
        assertFalse(ahead.contains(10f, 10f))
        assertTrue(ahead.contains(ahead.maxX + 3f, h / 2f, slackPx = 4f))
        val around = projectBoxToScreen(floatArrayOf(-1f, -1f, -1f, 1f, 1f, 1f), vp, w, h)!!
        assertTrue(around.behindCamera)
        val behind = projectBoxToScreen(floatArrayOf(-1f, -1f, 4f, 1f, 1f, 5f), vp, w, h)!!
        assertTrue(behind.behindCamera); assertFalse(behind.hasArea); assertFalse(behind.contains(w / 2f, h / 2f))
        assertNull(projectBoxToScreen(floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f), vp, 0, 0))
    }

    @Test fun fieldOfView() {
        assertEquals(90.0, CameraOptics.fieldOfViewDeg(2000.0, 1000.0), 1e-12)
        val (hFov, vFov) = CameraOptics.projectionFieldOfViewDeg(perspective(60.0, 0.5))
        assertEquals(60.0, vFov, 1e-4)
        assertEquals(Math.toDegrees(2 * kotlin.math.atan(0.5 * kotlin.math.tan(Math.toRadians(30.0)))), hFov, 1e-4)
        // An off-axis frustum: the full angle is the sum of the two edge angles.
        val p = perspective(60.0, 1.0, p8 = 0.2f)
        val expected = Math.toDegrees(kotlin.math.atan((1.0 + p[8]) / p[0]) + kotlin.math.atan((1.0 - p[8]) / p[0]))
        assertEquals(expected, CameraOptics.projectionFieldOfViewDeg(p).first, 1e-9)
        assertTrue(expected < 60.0)
    }

    private fun <T> assertNotNullValue(v: T?): T { assertNotNull(v); return v!! }
}
