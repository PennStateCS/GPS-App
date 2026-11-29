package app.surrealar.ui.openinar

import android.opengl.Matrix
import io.github.pennstatecs.geokit.ar.projection.projectToScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Screen projection used by the AR overlay, checked against the real android.opengl.Matrix
 * (supplied by Robolectric).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ArProjectionTest {

    private val w = 1000
    private val h = 500

    private fun identity() = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    /** Camera at origin looking down -Z with a simple perspective projection. */
    private fun perspectiveVp(): FloatArray {
        val proj = FloatArray(16)
        Matrix.perspectiveM(proj, 0, 60f, w.toFloat() / h, 0.1f, 100f)
        return proj
    }

    private fun point(x: Float, y: Float, z: Float) = floatArrayOf(x, y, z, 1f)

    // ── projectToScreen (geokit-ar) against the old android.opengl.Matrix path ─

    /** The pre-geokit implementation, kept here as the golden reference. */
    private fun oldProject(worldPos: FloatArray, vp: FloatArray): FloatArray? {
        val clip = FloatArray(4)
        Matrix.multiplyMV(clip, 0, vp, 0, worldPos, 0)
        if (clip[3] <= 0f) return null
        val ndcX = clip[0] / clip[3]
        val ndcY = clip[1] / clip[3]
        return floatArrayOf((ndcX + 1f) * 0.5f * w, (1f - ndcY) * 0.5f * h)
    }

    @Test
    fun libraryProjection_matchesAndroidMatrix() {
        val view = FloatArray(16)
        Matrix.setLookAtM(view, 0, 1f, 1.6f, 2f, 0.3f, 0.2f, -4f, 0f, 1f, 0f)
        val vp = FloatArray(16).also { Matrix.multiplyMM(it, 0, perspectiveVp(), 0, view, 0) }
        for (p in listOf(point(0f, 0f, -5f), point(3f, -1f, -20f), point(-7f, 2f, -3f), point(0.5f, 0.5f, 10f))) {
            val old = oldProject(p, vp)
            val new = projectToScreen(p, vp, w, h)
            if (old == null) { assertNull(new); continue }
            assertEquals(old[0], new!!.sx, 1e-3f)
            assertEquals(old[1], new.sy, 1e-3f)
        }
        assertTrue(projectToScreen(point(0f, 0f, -5f), identity(), w, h)!!.onScreen)
    }

    // Off-screen arrow edge maths moved to geokit-ar (screenEdgePoint, ScreenEdgeTest).
}
