package io.github.pennstatecs.geokit.ar.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Screen-edge point + off-screen arrow direction (moved from the app's `computeEdgeArrow`). */
class ScreenEdgeTest {

    private val w = 1000
    private val h = 500
    private val m = 40f

    /**
     * The app's pre-geokit `computeEdgeArrow`, verbatim except that it returns floats instead of
     * an Android PointF. Golden reference for valid inputs.
     */
    private fun oldComputeEdgeArrow(sx: Float, sy: Float, w: Int, h: Int, margin: Float): Triple<Float, Float, Float>? {
        if (w <= 0 || h <= 0) return null
        val cx = w / 2f
        val cy = h / 2f
        val dx = sx - cx
        val dy = sy - cy
        if (dx == 0f && dy == 0f) return null
        val tRight = if (dx > 0f) (w - margin - cx) / dx else Float.MAX_VALUE
        val tLeft = if (dx < 0f) (margin - cx) / dx else Float.MAX_VALUE
        val tBottom = if (dy > 0f) (h - margin - cy) / dy else Float.MAX_VALUE
        val tTop = if (dy < 0f) (margin - cy) / dy else Float.MAX_VALUE
        val t = minOf(tRight, tLeft, tBottom, tTop)
        if (t <= 0f || t == Float.MAX_VALUE) return null
        val ex = (cx + t * dx).coerceIn(margin, w - margin)
        val ey = (cy + t * dy).coerceIn(margin, h - margin)
        val angleDeg = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return Triple(ex, ey, angleDeg)
    }

    private fun assertValid(p: ScreenEdgePoint, w: Int, h: Int, margin: Float) {
        assertTrue(p.edgeX.isFinite() && p.edgeY.isFinite() && p.angleDeg.isFinite())
        assertTrue("x=${p.edgeX}", p.edgeX in margin..(w - margin))
        assertTrue("y=${p.edgeY}", p.edgeY in margin..(h - margin))
        assertTrue(p.angleDeg in -180f..180f)
    }

    // ── bit-for-bit against the old app implementation ──────────────────────

    @Test
    fun matchesOldImplementationBitForBit() {
        val rnd = Random(20261128)
        val sizes = listOf(1000 to 500, 500 to 1000, 1920 to 1080, 2560 to 1600, 801 to 601, 3 to 3)
        var compared = 0
        for ((vw, vh) in sizes) {
            for (i in 0 until 4000) {
                val margin = (rnd.nextDouble() * (minOf(vw, vh) / 2.0) * 0.99).toFloat()
                val sx = ((rnd.nextDouble() - 0.5) * vw * 40).toFloat()
                val sy = ((rnd.nextDouble() - 0.5) * vh * 40).toFloat()
                val old = oldComputeEdgeArrow(sx, sy, vw, vh, margin)
                val new = screenEdgePoint(sx, sy, vw, vh, margin)
                if (old == null) { assertNull(new); continue }
                assertNotNull(new)
                assertEquals(old.first.toRawBits(), new!!.edgeX.toRawBits())
                assertEquals(old.second.toRawBits(), new.edgeY.toRawBits())
                assertEquals(old.third.toRawBits(), new.angleDeg.toRawBits())
                compared++
            }
        }
        assertTrue(compared > 20000)
    }

    // ── each edge ───────────────────────────────────────────────────────────

    @Test
    fun right() {
        val p = screenEdgePoint(5000f, 250f, w, h, m)!!
        assertEquals(960f, p.edgeX, 1e-3f); assertEquals(250f, p.edgeY, 1e-3f); assertEquals(0f, p.angleDeg, 1e-3f)
    }

    @Test
    fun left() {
        val p = screenEdgePoint(-5000f, 250f, w, h, m)!!
        assertEquals(40f, p.edgeX, 1e-3f); assertEquals(250f, p.edgeY, 1e-3f); assertEquals(180f, p.angleDeg, 1e-3f)
    }

    @Test
    fun top() {
        val p = screenEdgePoint(500f, -3000f, w, h, m)!!
        assertEquals(500f, p.edgeX, 1e-3f); assertEquals(40f, p.edgeY, 1e-3f)
        assertEquals(-90f, p.angleDeg, 1e-3f)   // screen y down: up is -90
    }

    @Test
    fun bottom() {
        val p = screenEdgePoint(500f, 3000f, w, h, m)!!
        assertEquals(500f, p.edgeX, 1e-3f); assertEquals(460f, p.edgeY, 1e-3f); assertEquals(90f, p.angleDeg, 1e-3f)
    }

    @Test
    fun leftBelow_hitsBottomFirst() {
        val p = screenEdgePoint(-2000f, 2000f, w, h, m)!!
        assertValid(p, w, h, m)
        assertEquals(460f, p.edgeY, 1e-3f)
        assertTrue(p.angleDeg > 90f && p.angleDeg < 180f)
    }

    @Test
    fun directionMatchesPin_insideViewportToo() {
        val p = screenEdgePoint(900f, 450f, w, h, 0f)!!
        assertEquals(Math.toDegrees(Math.atan2(200.0, 400.0)).toFloat(), p.angleDeg, 1e-3f)
        assertEquals(1000f, p.edgeX, 1e-3f); assertEquals(500f, p.edgeY, 1e-3f)   // ray (400, 200) meets the corner
    }

    // ── corners ─────────────────────────────────────────────────────────────

    @Test
    fun exactDiagonals_landOnInsetCorners() {
        // Ray through the inset corner (cx ± 460, cy ± 210) scaled far out.
        val cases = listOf(
            Triple(500f + 4600f, 250f + 2100f, 960f to 460f),
            Triple(500f - 4600f, 250f + 2100f, 40f to 460f),
            Triple(500f + 4600f, 250f - 2100f, 960f to 40f),
            Triple(500f - 4600f, 250f - 2100f, 40f to 40f),
        )
        for ((sx, sy, corner) in cases) {
            val p = screenEdgePoint(sx, sy, w, h, m)!!
            assertValid(p, w, h, m)
            assertEquals(corner.first, p.edgeX, 1e-2f)
            assertEquals(corner.second, p.edgeY, 1e-2f)
        }
    }

    // ── aspect ratios ───────────────────────────────────────────────────────

    @Test
    fun portraitAndSquareViewports() {
        // Portrait 500x1000: a 45 deg ray hits the short (left/right) side first.
        val p = screenEdgePoint(250f + 5000f, 500f + 5000f, 500, 1000, 20f)!!
        assertEquals(480f, p.edgeX, 1e-3f); assertEquals(500f + 230f, p.edgeY, 1e-3f); assertEquals(45f, p.angleDeg, 1e-3f)
        // Square: 45 deg lands on the corner.
        val q = screenEdgePoint(9000f, 9000f, 800, 800, 10f)!!
        assertEquals(790f, q.edgeX, 1e-3f); assertEquals(790f, q.edgeY, 1e-3f)
        // Odd sizes keep the half-pixel centre.
        val r = screenEdgePoint(-1e6f, 300.5f, 801, 601, 0f)!!
        assertEquals(0f, r.edgeX, 1e-3f); assertEquals(300.5f, r.edgeY, 1e-3f)
    }

    @Test
    fun hugeFiniteCoordinates_stayInside() {
        for ((sx, sy) in listOf(Float.MAX_VALUE to 0f, -Float.MAX_VALUE to Float.MAX_VALUE, 1e30f to -1e30f, 501f to 250f)) {
            val p = screenEdgePoint(sx, sy, w, h, m)
            assertNotNull("($sx,$sy)", p)
            assertValid(p!!, w, h, m)
        }
    }

    // ── degenerate / invalid ────────────────────────────────────────────────

    @Test
    fun centre_returnsNull() {
        assertNull(screenEdgePoint(500f, 250f, w, h, m))
        assertNull(screenEdgePoint(400f, 300f, 800, 600, 0f))
    }

    @Test
    fun invalidViewport_returnsNull() {
        assertNull(screenEdgePoint(10f, 10f, 0, h, m))
        assertNull(screenEdgePoint(10f, 10f, w, 0, m))
        assertNull(screenEdgePoint(10f, 10f, -5, h, m))
    }

    @Test
    fun nonFiniteProjection_returnsNull() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertNull(screenEdgePoint(bad, 10f, w, h, m))
            assertNull(screenEdgePoint(10f, bad, w, h, m))
        }
    }

    @Test
    fun invalidMargin_returnsNull() {
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, -0.5f, 250f, 251f, 1000f)) {
            assertNull("margin=$bad", screenEdgePoint(5000f, 250f, w, h, bad))
        }
        // Just under half the smaller side is still usable.
        val p = screenEdgePoint(5000f, 250f, w, h, 249.9f)!!
        assertValid(p, w, h, 249.9f)
    }

    @Test
    fun marginTooLargeForTinySurface_isNullNotCrash() {
        // The old code threw IllegalArgumentException from coerceIn(min > max) here.
        assertNull(screenEdgePoint(5000f, 50f, 1000, 100, 60f))
    }
}
