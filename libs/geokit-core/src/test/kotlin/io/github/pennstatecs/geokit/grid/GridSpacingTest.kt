package io.github.pennstatecs.geokit.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GridSpacingTest {

    @Test
    fun `nice sequence is the survey map's historical sequence`() {
        assertEquals(
            listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0),
            GridSpacing.NICE_SPACINGS_M,
        )
    }

    @Test
    fun `nearest picks the closest spacing in ratio and clamps`() {
        assertEquals(50.0, GridSpacing.nearest(110.0 * 0.45), 0.0)     // 49.5 m
        assertEquals(500.0, GridSpacing.nearest(550.0), 0.0)
        assertEquals(0.5, GridSpacing.nearest(0.55), 0.0)
        assertEquals(0.5, GridSpacing.nearest(0.01), 0.0)
        assertEquals(5000.0, GridSpacing.nearest(1e9), 0.0)
        // Ratio, not difference: 7 m is closer to 5 (ratio 1.4) than to 10 (ratio 1.43).
        assertEquals(5.0, GridSpacing.nearest(7.0), 0.0)
        assertEquals(10.0, GridSpacing.nearest(7.1), 0.0)
    }

    @Test
    fun `nearest handles degenerate input`() {
        assertEquals(0.5, GridSpacing.nearest(0.0), 0.0)
        assertEquals(0.5, GridSpacing.nearest(-3.0), 0.0)
        assertEquals(0.5, GridSpacing.nearest(Double.NaN), 0.0)
        assertEquals(5000.0, GridSpacing.nearest(Double.POSITIVE_INFINITY), 0.0)
        assertEquals(0.5, GridSpacing.nearest(Double.MIN_VALUE), 0.0)
        assertEquals(0.5, GridSpacing.nearest(Double.NEGATIVE_INFINITY), 0.0)
        assertEquals(5000.0, GridSpacing.nearest(Double.MAX_VALUE), 0.0)
    }

    @Test
    fun `step moves along the sequence and clamps at its ends`() {
        assertEquals(5.0, GridSpacing.step(10.0, -1), 0.0)
        assertEquals(50.0, GridSpacing.step(10.0, 2), 0.0)
        assertEquals(10.0, GridSpacing.step(10.0, 0), 0.0)
        assertEquals(0.5, GridSpacing.step(0.5, -1), 0.0)
        assertEquals(5000.0, GridSpacing.step(5000.0, 2), 0.0)
        assertEquals(4, GridSpacing.indexOf(10.0))
        assertEquals(4, GridSpacing.indexOf(11.0))
        assertEquals(5000.0, GridSpacing.step(10.0, Int.MAX_VALUE), 0.0)
        assertEquals(0.5, GridSpacing.step(10.0, Int.MIN_VALUE), 0.0)
        assertEquals(GridSpacing.NICE_SPACINGS_M.lastIndex, GridSpacing.indexOf(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `next coarser`() {
        assertEquals(20.0, GridSpacing.nextCoarser(10.0)!!, 0.0)
        assertEquals(20.0, GridSpacing.nextCoarser(12.0)!!, 0.0)
        assertNull(GridSpacing.nextCoarser(5000.0))
    }
    @Test fun `public spacing sequence cannot be mutated`() {
        val attempt = runCatching { (GridSpacing.NICE_SPACINGS_M as MutableList<Double>)[0] = 99.0 }
        org.junit.Assert.assertTrue(attempt.isFailure)
        assertEquals(0.5, GridSpacing.NICE_SPACINGS_M.first(), 0.0)
    }
}
