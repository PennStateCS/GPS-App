package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/**
 * Edge paths of the SPCS2022 projections ([Lcc1], [HomB]) checked against an independent implementation:
 * `projection/proj_edge_vectors.csv` holds PROJ 9.8.1 (pyproj 3.8.0) forward projections for synthetic
 * parameter sets (southern-hemisphere origin/centre, negative azimuth, zones crossing the antimeridian,
 * gamma different from alpha). The generator is recorded in the file header. The inverse is checked as
 * the inverse of PROJ's forward output (independent), and parameter validation as documented.
 */
class ProjectionEdgeCaseTest {

    private data class Row(
        val set: String, val method: ProjectionMethod, val params: Map<String, Double>,
        val lat: Double, val lon: Double, val e: Double, val n: Double,
    )

    private val rows: List<Row> by lazy {
        val text = requireNotNull(javaClass.getResourceAsStream("/projection/proj_edge_vectors.csv")) {
            "missing test resource projection/proj_edge_vectors.csv"
        }.bufferedReader().readText()
        text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).map { line ->
            val c = line.split(',')
            Row(
                set = c[0],
                method = requireNotNull(ProjectionMethod.fromToken(c[1])),
                params = c[2].split(';').associate { kv -> kv.substringBefore('=') to kv.substringAfter('=').toDouble() },
                lat = c[3].toDouble(), lon = c[4].toDouble(), e = c[5].toDouble(), n = c[6].toDouble(),
            )
        }.toList()
    }

    private fun lon180(d: Double): Double {
        var x = d
        while (x > 180.0) x -= 360.0
        while (x < -180.0) x += 360.0
        return x
    }

    @Test
    fun `edge-case vectors cover every synthetic set`() {
        assertEquals(
            setOf("H_SOUTH", "H_DATELINE", "H_DATELINE_W", "H_GAMMA_DIFF", "L_SOUTH", "L_DATELINE", "L_DATELINE_W"),
            rows.map { it.set }.toSet(),
        )
        assertEquals(30, rows.size)
    }

    @Test
    fun `forward matches PROJ to 0,1 mm on edge-case zones`() {
        var worst = 0.0
        for (r in rows) {
            val proj = r.method.create(r.params)
            assertSame(r.method, proj.method)
            val (e, n) = proj.forward(r.lat, r.lon)
            val err = max(abs(e - r.e), abs(n - r.n))
            worst = max(worst, err)
            assertTrue("${r.set} at ${r.lat},${r.lon}: |GeoKit - PROJ| = $err m", err <= 1e-4)
        }
        assertTrue(worst <= 1e-4)
    }

    @Test
    fun `inverse of PROJ grid coordinates recovers the geodetic input`() {
        for (r in rows) {
            val proj = r.method.create(r.params)
            val (lat, lon) = requireNotNull(ProjectionMethod.inverse(proj, r.e, r.n))
            // 1e-9 deg is about 0,1 mm; PROJ output is rounded to 1 micrometre.
            assertEquals("${r.set} lat", r.lat, lat, 1e-9)
            assertEquals("${r.set} lon", 0.0, lon180(lon - r.lon), 1e-9)
            assertTrue("${r.set} inverse longitude stays within -180..180 ($lon)", lon >= -180.0 && lon <= 180.0)
        }
    }

    @Test
    fun `antimeridian zones return longitudes on the input side of 180`() {
        // A point east of 180 must come back negative, a point west of it positive.
        for (r in rows.filter { it.set.contains("DATELINE") }) {
            val proj = r.method.create(r.params)
            val (_, lon) = requireNotNull(ProjectionMethod.inverse(proj, r.e, r.n))
            assertEquals("${r.set} ${r.lon}", r.lon, lon, 1e-9)
        }
    }

    @Test
    fun `projections report their parameters under the catalog keys`() {
        for (r in rows.distinctBy { it.set }) {
            val proj = r.method.create(r.params)
            assertEquals(r.method.parameterNames, proj.parameters.keys.toList())
            for ((k, v) in r.params) assertEquals("${r.set} $k", v, proj.parameters.getValue(k), 0.0)
        }
    }

    @Test
    fun `HomB rejects equator centre, polar centre, zero or right-angle azimuth and non-positive scale`() {
        val ok = { lat: Double, az: Double, k: Double -> HomB(lat, -100.0, az, az, k, 0.0, 0.0) }
        ok(40.0, 20.0, 1.0)
        assertThrows(IllegalArgumentException::class.java) { ok(0.0, 20.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(90.0, 20.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(-90.0, 20.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, 0.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, 90.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, -90.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, 20.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, 20.0, -1.0) }
    }

    @Test
    fun `Lcc1 rejects equator origin, polar origin and non-positive scale`() {
        val ok = { lat: Double, k: Double -> Lcc1(lat, -100.0, k, 0.0, 0.0) }
        ok(-40.0, 0.9999)
        assertThrows(IllegalArgumentException::class.java) { ok(0.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(90.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(-90.0, 1.0) }
        assertThrows(IllegalArgumentException::class.java) { ok(40.0, 0.0) }
    }

    @Test
    fun `natural origin maps to the false easting and northing exactly`() {
        // Definition of the methods' false origin (EPSG GN 7-2), independent of PROJ.
        val lcc = Lcc1(-14.25, -170.0, 1.0, 500000.0, 500000.0)
        val (e1, n1) = lcc.forward(-14.25, -170.0)
        assertEquals(500000.0, e1, 1e-9)
        assertEquals(500000.0, n1, 1e-9)
        val hom = HomB(-14.25, -170.5, -35.0, -35.0, 0.9999, 500000.0, 300000.0)
        val (e2, n2) = hom.forward(-14.25, -170.5)
        assertEquals(500000.0, e2, 1e-6)
        assertEquals(300000.0, n2, 1e-6)
    }

    @Test
    fun `create rejects a missing or non-finite parameter and a non-GRS80 ellipsoid`() {
        val p = mapOf("lat_0" to 40.0, "lon_0" to -100.0, "k_0" to 1.0, "x_0" to 0.0, "y_0" to 0.0)
        val m = ProjectionMethod.LAMBERT_CONIC_CONFORMAL_1SP
        m.create(p)
        assertThrows(IllegalArgumentException::class.java) { m.create(p - "k_0") }
        assertThrows(IllegalArgumentException::class.java) { m.create(p + ("k_0" to Double.NaN)) }
        assertThrows(IllegalArgumentException::class.java) { m.create(p + ("x_0" to Double.POSITIVE_INFINITY)) }
        assertThrows(IllegalArgumentException::class.java) { m.create(p, Ellipsoid.WGS84) }
        // Transverse Mercator is the one method allowed on another ellipsoid.
        val tm = ProjectionMethod.TRANSVERSE_MERCATOR.create(p, Ellipsoid.WGS84)
        assertSame(ProjectionMethod.TRANSVERSE_MERCATOR, tm.method)
    }

    @Test
    fun `fromToken accepts EPSG codes and mixed case, rejects unknown`() {
        assertSame(ProjectionMethod.HOTINE_OBLIQUE_MERCATOR_B, ProjectionMethod.fromToken("9815"))
        assertSame(ProjectionMethod.LAMBERT_CONIC_CONFORMAL_1SP, ProjectionMethod.fromToken(" LCC1SP "))
        assertSame(ProjectionMethod.TRANSVERSE_MERCATOR, ProjectionMethod.fromToken("9807"))
        assertNull(ProjectionMethod.fromToken("merc"))
        assertNull(ProjectionMethod.fromToken(""))
    }

    @Test
    fun `inverse dispatch round-trips Lcc2 and is null for HomA`() {
        // Round-trip identity (forward then inverse) for the 2SP conic; HomA has no inverse by design.
        val lcc2 = ProjectionMethod.LAMBERT_CONIC_CONFORMAL_2SP.create(
            mapOf("lat_0" to 39.333333333333336, "lon_0" to -77.75, "lat_1" to 40.96666666666667,
                "lat_2" to 39.93333333333333, "x_0" to 600000.0, "y_0" to 0.0),
        )
        val (e, n) = lcc2.forward(40.5, -78.2)
        val (lat, lon) = requireNotNull(ProjectionMethod.inverse(lcc2, e, n))
        assertEquals(40.5, lat, 1e-10)
        assertEquals(-78.2, lon, 1e-10)
        val homA = ProjectionMethod.HOTINE_OBLIQUE_MERCATOR_A.create(
            mapOf("lat_0" to 57.0, "lonc" to -133.66666666666666, "alpha" to -36.86989764583333,
                "gamma" to -36.86989764583333, "k_0" to 0.9999, "x_0" to 5000000.0, "y_0" to -5000000.0),
        )
        assertSame(ProjectionMethod.HOTINE_OBLIQUE_MERCATOR_A, homA.method)
        assertNull(ProjectionMethod.inverse(homA, 0.0, 0.0))
    }
}
