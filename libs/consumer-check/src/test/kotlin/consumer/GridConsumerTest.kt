package consumer

import io.github.pennstatecs.geokit.grid.GeoViewport
import io.github.pennstatecs.geokit.grid.GridCrs
import io.github.pennstatecs.geokit.grid.GridRequest
import io.github.pennstatecs.geokit.grid.GridResult
import io.github.pennstatecs.geokit.grid.GridSpacing
import io.github.pennstatecs.geokit.grid.GridUnsupportedReason
import io.github.pennstatecs.geokit.grid.ProjectedGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** An outside project drawing a survey grid from the published geokit-core artifact. */
class GridConsumerTest {

    @Test
    fun `grid across a zone boundary from the published artifact`() {
        val spacing = GridSpacing.nearest(110.0 * 0.9)          // map scale 0.9 m/dp → 100 m
        assertEquals(100.0, spacing, 0.0)
        val r = ProjectedGrid.generate(GridRequest(GeoViewport(40.0, -78.02, 40.02, -77.99), spacing))
        assertTrue("$r", r is GridResult.Grid)
        val g = r as GridResult.Grid
        assertEquals("EPSG:32617", g.crs.id)
        for (line in g.eastingLines) for (v in line.vertices) {
            assertEquals(line.valueM, g.crs.forward(v.latDeg, v.lonDeg).first, 1e-6)
        }
    }

    @Test
    fun `unsupported viewports are typed results`() {
        val r = ProjectedGrid.generate(GridRequest(GeoViewport(51.0, 179.9, 51.1, -179.9), 100.0, crs = GridCrs.UtmZone(60, 'N')))
        assertEquals(GridUnsupportedReason.ANTIMERIDIAN_CROSSING, (r as GridResult.Unsupported).reason)
    }
}
