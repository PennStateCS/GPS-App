package io.github.pennstatecs.geokit.grid

import io.github.pennstatecs.geokit.crs.CrsDefinition
import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.projection.Utm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.floor

class ProjectedGridTest {

    private fun grid(request: GridRequest): GridResult.Grid {
        val r = ProjectedGrid.generate(request)
        if (r !is GridResult.Grid) fail("expected a grid, was $r")
        return r as GridResult.Grid
    }

    private fun reason(request: GridRequest): GridUnsupportedReason {
        val r = ProjectedGrid.generate(request)
        if (r !is GridResult.Unsupported) fail("expected Unsupported, was $r")
        return (r as GridResult.Unsupported).reason
    }

    /** Every vertex of every line projects back (in the grid's one CRS) onto the line's value. */
    private fun assertLinesConsistent(g: GridResult.Grid, toleranceM: Double = 1e-6) {
        for (line in g.eastingLines + g.northingLines) {
            for (v in line.vertices) {
                val (e, n) = g.crs.forward(v.latDeg, v.lonDeg)
                val value = if (line.axis == GridAxis.CONSTANT_EASTING) e else n
                assertEquals("${g.crs.id} ${line.axis} ${line.valueM} at $v", line.valueM, value, toleranceM)
            }
        }
    }

    private fun assertAligned(g: GridResult.Grid) {
        for (line in g.eastingLines + g.northingLines) {
            val k = line.valueM / g.spacingM
            assertEquals("${line.valueM} is a multiple of ${g.spacingM}", floor(k + 0.5), k, 0.0)
        }
        val b = g.bounds
        g.eastingLines.zipWithNext().forEach { (a, c) -> assertEquals(g.spacingM, c.valueM - a.valueM, 1e-9) }
        g.northingLines.zipWithNext().forEach { (a, c) -> assertEquals(g.spacingM, c.valueM - a.valueM, 1e-9) }
        assertTrue(g.eastingLines.first().valueM >= b.minEastingM && g.eastingLines.first().valueM - g.spacingM < b.minEastingM)
        assertTrue(g.eastingLines.last().valueM <= b.maxEastingM && g.eastingLines.last().valueM + g.spacingM > b.maxEastingM)
        assertTrue(g.northingLines.first().valueM >= b.minNorthingM && g.northingLines.first().valueM - g.spacingM < b.minNorthingM)
        assertTrue(g.northingLines.last().valueM <= b.maxNorthingM && g.northingLines.last().valueM + g.spacingM > b.maxNorthingM)
    }

    // ---- ordinary viewports ----

    @Test
    fun `single zone viewport gives aligned constant easting and northing lines`() {
        val g = grid(GridRequest(GeoViewport(40.79, -77.87, 40.80, -77.85), 100.0))
        assertEquals("EPSG:32618", g.crs.id)
        assertEquals(100.0, g.spacingM, 0.0)
        assertEquals(100.0, g.requestedSpacingM, 0.0)
        assertTrue(g.eastingLines.size in 15..18)     // ~1.7 km wide
        assertTrue(g.northingLines.size in 10..12)    // ~1.1 km high
        assertAligned(g)
        assertLinesConsistent(g)
        g.eastingLines.forEach { assertEquals(GridRequest.DEFAULT_SEGMENTS_PER_LINE + 1, it.vertices.size) }
        // Constant-easting vertices run south → north, constant-northing ones west → east.
        g.eastingLines.forEach { l -> l.vertices.zipWithNext().forEach { (a, b) -> assertTrue(b.latDeg > a.latDeg) } }
        g.northingLines.forEach { l -> l.vertices.zipWithNext().forEach { (a, b) -> assertTrue(b.lonDeg > a.lonDeg) } }
    }

    @Test
    fun `half metre spacing aligns exactly at large northings`() {
        val g = grid(GridRequest(GeoViewport(-33.8701, 151.2090, -33.8699, 151.2093), 0.5))
        assertEquals("EPSG:32756", g.crs.id)     // southern hemisphere: false northing 10 000 km
        assertTrue(g.northingLines.first().valueM > 6_000_000.0)
        assertAligned(g)
        assertLinesConsistent(g)
    }

    @Test
    fun `southern hemisphere viewport uses the southern zone`() {
        val g = grid(GridRequest(GeoViewport(-33.88, 151.20, -33.86, 151.22), 200.0))
        assertEquals("EPSG:32756", g.crs.id)
        assertAligned(g)
        assertLinesConsistent(g)
    }

    // ---- one CRS across zone boundaries and the equator ----

    @Test
    fun `viewport across a UTM zone boundary uses the centre zone for every vertex`() {
        // -78° is the zone 17 | 18 boundary; the centre (-78.005) is in zone 17.
        val v = GeoViewport(40.0, -78.02, 40.02, -77.99)
        assertNotEquals(Utm.forward(40.01, -77.99).zone, Utm.forward(40.01, -78.02).zone)   // automatic zones differ
        val g = grid(GridRequest(v, 100.0))
        assertEquals("EPSG:32617", g.crs.id)
        assertAligned(g)
        assertLinesConsistent(g)   // includes the vertices east of -78° (zone 18 by longitude)
        assertTrue(g.eastingLines.any { l -> l.vertices.any { it.lonDeg > -78.0 } })
        // An explicit zone overrides the centre.
        val g18 = grid(GridRequest(v, 100.0, crs = GridCrs.UtmZone(18, 'N')))
        assertEquals("EPSG:32618", g18.crs.id)
        assertLinesConsistent(g18)
    }

    @Test
    fun `viewport across the equator keeps the centre hemisphere`() {
        val g = grid(GridRequest(GeoViewport(-0.01, -75.01, 0.02, -74.99), 100.0))
        assertEquals("EPSG:32618", g.crs.id)          // centre latitude 0.005 → north
        assertTrue(g.bounds.minNorthingM < 0.0)       // south of the equator: negative northing, not 10 000 km
        assertTrue(g.northingLines.first().valueM < 0.0)
        assertAligned(g)
        assertLinesConsistent(g)
        // PROJ (utm_vectors.csv, zone 18N): (0°, -75°) → (500000, 0). The N = 0 line is the equator and the
        // E = 500000 line the central meridian.
        val equator = g.northingLines.single { it.valueM == 0.0 }
        equator.vertices.forEach { assertEquals(0.0, it.latDeg, 1e-12) }
        val meridian = g.eastingLines.single { it.valueM == 500_000.0 }
        meridian.vertices.forEach { assertEquals(-75.0, it.lonDeg, 1e-12) }

        val south = grid(GridRequest(GeoViewport(-0.02, -75.01, 0.01, -74.99), 100.0))
        assertEquals("EPSG:32718", south.crs.id)      // centre -0.005 → south, northings near 10 000 km
        assertTrue(south.bounds.maxNorthingM > 10_000_000.0)
        assertLinesConsistent(south)
    }

    // ---- reference vectors ----

    @Test
    fun `grid CRS reproduces PROJ UTM vectors around zone 18N points, including the zone edge`() {
        val rows = File("src/test/resources/utm/utm_vectors.csv").readLines()
            .filter { it.startsWith("18,N,41.3477,") || it.startsWith("18,N,18.4655,") }
            .map { it.split(',') }
        assertTrue(rows.size >= 16)
        for (r in rows) {
            val lat = r[2].toDouble(); val lon = r[3].toDouble()
            val v = GeoViewport(lat - 0.004, lon - 0.004, lat + 0.004, lon + 0.004)
            val g = grid(GridRequest(v, 50.0, crs = GridCrs.UtmZone(18, 'N')))   // -72.0 is zone 19 by longitude
            val (e, n) = g.crs.forward(lat, lon)
            assertEquals(r[4].toDouble(), e, 1e-3)
            assertEquals(r[5].toDouble(), n, 1e-3)
            assertTrue(e in g.bounds.minEastingM..g.bounds.maxEastingM && n in g.bounds.minNorthingM..g.bounds.maxNorthingM)
            assertLinesConsistent(g)
        }
    }

    // ---- edge sampling ----

    @Test
    fun `projected bounds come from the edges, not only the corners`() {
        // Parallels curve in transverse Mercator: along the south edge the northing is lowest at the central
        // meridian (-75°), mid-edge, ~480 m below the corners for a 2° wide viewport at 40°N.
        val v = GeoViewport(40.0, -76.0, 40.1, -74.0)
        val g = grid(GridRequest(v, 5000.0))
        val cornerMinN = listOf(v.westDeg, v.eastDeg).minOf { g.crs.forward(v.southDeg, it).second }
        assertTrue("edge min ${g.bounds.minNorthingM} vs corner $cornerMinN", g.bounds.minNorthingM < cornerMinN - 400.0)
        assertEquals(g.crs.forward(40.0, -75.0).second, g.bounds.minNorthingM, 1e-6)
        assertLinesConsistent(g)
    }

    // ---- unsupported cases ----

    @Test
    fun `antimeridian crossing is rejected`() {
        assertEquals(GridUnsupportedReason.ANTIMERIDIAN_CROSSING, reason(GridRequest(GeoViewport(51.0, 179.9, 51.1, -179.9), 100.0)))
    }

    @Test
    fun `invalid coordinates are rejected`() {
        val bad = listOf(
            GeoViewport(Double.NaN, -77.0, 40.0, -76.0), GeoViewport(40.0, -77.0, 40.1, Double.POSITIVE_INFINITY),
            GeoViewport(89.0, -77.0, 91.0, -76.0), GeoViewport(40.0, -181.0, 40.1, -76.0), GeoViewport(40.0, -77.0, 40.1, 180.5),
        )
        bad.forEach { assertEquals("$it", GridUnsupportedReason.INVALID_COORDINATES, reason(GridRequest(it, 100.0))) }
    }

    @Test
    fun `invalid spacing is rejected`() {
        val v = GeoViewport(40.79, -77.87, 40.80, -77.85)
        listOf(0.0, -10.0, Double.NaN, Double.POSITIVE_INFINITY).forEach {
            assertEquals("$it", GridUnsupportedReason.INVALID_SPACING, reason(GridRequest(v, it)))
        }
    }

    @Test
    fun `zero area viewports are rejected`() {
        assertEquals(GridUnsupportedReason.DEGENERATE_BOUNDS, reason(GridRequest(GeoViewport(40.0, -77.0, 40.0, -76.9), 10.0)))
        assertEquals(GridUnsupportedReason.DEGENERATE_BOUNDS, reason(GridRequest(GeoViewport(40.0, -77.0, 40.1, -77.0), 10.0)))
        assertEquals(GridUnsupportedReason.DEGENERATE_BOUNDS, reason(GridRequest(GeoViewport(40.1, -77.0, 40.0, -76.9), 10.0)))
    }

    @Test
    fun `line limit is enforced, or the spacing coarsened when allowed`() {
        val v = GeoViewport(40.75, -77.90, 40.85, -77.80)      // ~8.4 km × 11.1 km
        assertEquals(GridUnsupportedReason.TOO_MANY_LINES, reason(GridRequest(v, 10.0)))
        val g = grid(GridRequest(v, 10.0, coarsenToFit = true))
        assertEquals(10.0, g.requestedSpacingM, 0.0)
        assertEquals(200.0, g.spacingM, 0.0)                    // 100 m would need 111 northing lines
        assertTrue(g.eastingLines.size <= 80 && g.northingLines.size <= 80)
        assertAligned(g)
        // A custom limit.
        assertEquals(GridUnsupportedReason.TOO_MANY_LINES, reason(GridRequest(v, 1000.0, maxLinesPerAxis = 5)))
        // No nice spacing fits: still refused, never truncated.
        assertEquals(GridUnsupportedReason.TOO_MANY_LINES,
            reason(GridRequest(v, 1000.0, maxLinesPerAxis = 1, coarsenToFit = true)))
    }

    @Test
    fun `spacing larger than the viewport gives an empty grid`() {
        val g = grid(GridRequest(GeoViewport(40.7901, -77.8601, 40.7902, -77.8600), 5000.0))
        assertTrue(g.lineCount <= 2)
    }

    @Test
    fun `large viewports are rejected`() {
        assertEquals(GridUnsupportedReason.EXTENT_TOO_LARGE, reason(GridRequest(GeoViewport(38.0, -77.0, 41.0, -74.0), 5000.0)))
        assertEquals(GridUnsupportedReason.EXTENT_TOO_LARGE,
            reason(GridRequest(GeoViewport(40.0, -75.1, 40.2, -74.9), 1000.0, maxExtentM = 10_000.0)))
    }

    @Test
    fun `viewport outside the chosen CRS domain is rejected`() {
        val pennNorth = (CrsRegistry.DEFAULT.byEpsg(6562) as CrsLookup.Found).definition
        val california = GeoViewport(37.0, -122.1, 37.01, -122.09)
        assertEquals(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN, reason(GridRequest(california, 100.0, crs = GridCrs.Projected(pennNorth))))
        assertEquals(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN, reason(GridRequest(california, 100.0, crs = GridCrs.UtmZone(18, 'N'))))
        // Beyond 84°N + margin.
        assertEquals(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN, reason(GridRequest(GeoViewport(86.0, 10.0, 86.01, 10.05), 10.0)))
    }

    @Test
    fun `State Plane grid in its zone`() {
        val pennNorth = (CrsRegistry.DEFAULT.byEpsg(6562) as CrsLookup.Found).definition
        val g = grid(GridRequest(GeoViewport(41.34, -76.03, 41.36, -76.01), 100.0, crs = GridCrs.Projected(pennNorth)))
        assertEquals("EPSG:6562", g.crs.id)
        assertAligned(g)
        assertLinesConsistent(g)
    }

    @Test
    fun `geographic or non-invertible CRSs are unsupported`() {
        val geographic: CrsDefinition = CrsRegistry.DEFAULT.geographic(ReferenceFrame.NAD83_2011)
        val v = GeoViewport(57.0, -134.0, 57.01, -133.99)
        assertEquals(GridUnsupportedReason.UNSUPPORTED_CRS, reason(GridRequest(v, 100.0, crs = GridCrs.Projected(geographic))))
        val alaska1 = (CrsRegistry.DEFAULT.byEpsg(6394) as CrsLookup.Found).definition   // Hotine variant A: no inverse
        assertEquals(GridUnsupportedReason.UNSUPPORTED_CRS, reason(GridRequest(v, 100.0, crs = GridCrs.Projected(alaska1))))
    }

    @Test
    fun `request configuration is validated`() {
        val v = GeoViewport(40.79, -77.87, 40.80, -77.85)
        listOf<() -> Unit>(
            { GridRequest(v, 10.0, maxLinesPerAxis = 0) },
            { GridRequest(v, 10.0, segmentsPerLine = 0) },
            { GridRequest(v, 10.0, edgeSamplesPerSide = 1) },
            { GridRequest(v, 10.0, maxExtentM = Double.NaN) },
            { GridRequest(v, 10.0, domainMarginDeg = -1.0) },
            { GridCrs.UtmZone(61, 'N') },
            { GridCrs.UtmZone(18, 'X') },
        ).forEach { make ->
            try { make(); fail("expected IllegalArgumentException") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test
    fun `more segments give more vertices on the same lines`() {
        val v = GeoViewport(40.79, -77.87, 40.80, -77.85)
        val a = grid(GridRequest(v, 100.0, segmentsPerLine = 1))
        val b = grid(GridRequest(v, 100.0, segmentsPerLine = 32))
        assertEquals(a.eastingLines.map { it.valueM }, b.eastingLines.map { it.valueM })
        assertEquals(2, a.eastingLines.first().vertices.size)
        assertEquals(33, b.eastingLines.first().vertices.size)
        // End points agree.
        assertEquals(a.eastingLines.first().vertices.first(), b.eastingLines.first().vertices.first())
        assertTrue(abs(a.eastingLines.first().vertices.last().latDeg - b.eastingLines.first().vertices.last().latDeg) < 1e-12)
        assertLinesConsistent(b)
    }
    @Test fun `extreme spacing never bypasses the line limit`() {
        val v = GeoViewport(40.79, -77.87, 40.80, -77.85)
        for (spacing in listOf(Double.MIN_VALUE, 1e-300, 1e-20, 1e-10)) {
            assertEquals(GridUnsupportedReason.TOO_MANY_LINES, reason(GridRequest(v, spacing)))
            val g = grid(GridRequest(v, spacing, coarsenToFit = true))
            assertTrue(g.eastingLines.size <= 80 && g.northingLines.size <= 80)
            assertTrue(g.spacingM > spacing)
        }
    }

    @Test fun `direct CRS resolution rejects invalid viewport coordinates`() {
        val attempt = runCatching {
            ProjectedGrid.resolveCrs(GridCrs.ViewportCentreUtm, GeoViewport(Double.NaN, -77.0, 40.0, -76.0))
        }
        assertTrue(attempt.exceptionOrNull() is IllegalArgumentException)
    }
}
