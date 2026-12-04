package io.github.pennstatecs.geokit.models.exchange

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class GeoJsonWriterTest {
    private fun p(lon: Double, lat: Double, h: Double? = null) = GeoJsonPosition.of(lon, lat, h)

    private fun positions(g: GeoJsonGeometry?): List<GeoJsonPosition> = when (g) {
        null -> emptyList()
        is GeoJsonGeometry.Point -> listOf(g.position)
        is GeoJsonGeometry.MultiPoint -> g.positions
        is GeoJsonGeometry.LineString -> g.positions
        is GeoJsonGeometry.MultiLineString -> g.lines.flatten()
        is GeoJsonGeometry.Polygon -> g.rings.flatten()
        is GeoJsonGeometry.MultiPolygon -> g.polygons.flatten().flatten()
        is GeoJsonGeometry.GeometryCollection -> g.geometries.flatMap(::positions)
    }

    private val sample = """
        {"type":"FeatureCollection","name":"site","bbox":[-77.9,40.7,-77.8,40.8],"features":[
          {"type":"Feature","id":7,"geometry":{"type":"Point","coordinates":[-77.86,40.8,330.125]},"properties":{"code":"CP1","n":[1,2]}},
          {"type":"Feature","id":"a-1","bbox":[-77.9,40.7,-77.8,40.8],"geometry":{"type":"LineString","coordinates":[[-77.9,40.7],[-77.8,40.8]]},"properties":null,"layer":"edge"},
          {"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]],[[0.2,0.2],[0.2,0.8],[0.8,0.8],[0.8,0.2],[0.2,0.2]]]},"properties":{}},
          {"type":"Feature","geometry":{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[1,2]},{"type":"MultiPoint","coordinates":[[3,4],[5,6]]}]},"properties":null},
          {"type":"Feature","geometry":null,"properties":{"note":"no geometry"}}
        ]}""".trimIndent()

    @Test fun readWriteReadPreservesFeaturesIdsPropertiesBboxAndForeignMembers() {
        val a = GeoJson.read(sample)
        val text = GeoJsonWriter.write(a)
        val b = GeoJson.read(text)
        assertEquals(a.features.size, b.features.size)
        for ((fa, fb) in a.features.zip(b.features)) {
            assertEquals(fa.id, fb.id); assertEquals(fa.idIsNumber, fb.idIsNumber)
            assertEquals(fa.geometry?.javaClass, fb.geometry?.javaClass)
            val pa = positions(fa.geometry); val pb = positions(fb.geometry)
            assertEquals(pa.size, pb.size)
            for ((x, y) in pa.zip(pb)) { assertEquals(x.lonDeg, y.lonDeg, 0.0); assertEquals(x.latDeg, y.latDeg, 0.0); assertEquals(x.heightM, y.heightM) }
            if (fa.propertiesJson == null) assertNull(fb.propertiesJson) else assertEquals(JSONObject(fa.propertiesJson!!).toString(), JSONObject(fb.propertiesJson!!).toString())
            assertEquals(fa.bbox()?.toList(), fb.bbox()?.toList())
            assertEquals(fa.foreignMembersJson, fb.foreignMembersJson)
        }
        assertEquals("""{"name":"site"}""", b.foreignMembersJson)
        assertEquals("""{"layer":"edge"}""", b.features[1].foreignMembersJson)
        assertTrue(text.contains("\"id\":7,") && text.contains("\"id\":\"a-1\""))
        // Writing is a fixed point after the first round.
        assertEquals(text, GeoJsonWriter.write(b))
    }

    @Test fun randomPositionsRoundTripWithinTheRequestedDecimals() {
        val r = Random(3)
        for (decimals in listOf(6, 9, 12)) {
            val ps = List(500) { p(r.nextDouble(-180.0, 180.0), r.nextDouble(-90.0, 90.0), r.nextDouble(-100.0, 9000.0)) }
            val f = GeoJsonFeature.of(GeoJsonGeometry.multiPoint(ps))
            val back = positions(GeoJson.read(GeoJsonWriter.write(listOf(f), GeoJsonWriteOptions(coordinateDecimals = decimals, heightDecimals = 3))).features[0].geometry)
            for ((x, y) in ps.zip(back)) {
                // Half a unit in the last place, plus the double rounding of parsing the decimal back.
                val tol = 0.5 * Math.pow(10.0, -decimals.toDouble()) * (1 + 1e-9) + Math.ulp(180.0)
                assertTrue(abs(x.lonDeg - y.lonDeg) <= tol && abs(x.latDeg - y.latDeg) <= tol)
                assertTrue(abs(x.heightM!! - y.heightM!!) <= 0.0005 * (1 + 1e-9) + Math.ulp(9000.0))
            }
        }
    }

    @Test fun numbersArePlainAndRoundedHalfEven() {
        assertEquals("0.000001", GeoJsonWriter.num(1e-6, 9))
        assertEquals("0", GeoJsonWriter.num(-1e-12, 9))
        assertEquals("12", GeoJsonWriter.num(12.0, 4))
        assertEquals("0.12", GeoJsonWriter.num(0.125, 2))     // 0.125 is exact in binary: ties go to even
        assertEquals("0.38", GeoJsonWriter.num(0.375, 2))
        assertFalse(GeoJsonWriter.write(listOf(GeoJsonFeature.of(GeoJsonGeometry.point(p(1e-7, -3e-8))))).contains("E"))
    }

    @Test fun ringsAreRewoundToTheRightHandRuleOnlyWhenAsked() {
        val cw = listOf(p(0.0, 0.0), p(0.0, 1.0), p(1.0, 1.0), p(1.0, 0.0), p(0.0, 0.0))
        val ccwHole = listOf(p(0.2, 0.2), p(0.8, 0.2), p(0.8, 0.8), p(0.2, 0.8), p(0.2, 0.2))
        val f = GeoJsonFeature.of(GeoJsonGeometry.polygon(listOf(cw, ccwHole)))
        fun area(r: List<GeoJsonPosition>) = (0 until r.size - 1).sumOf { r[it].lonDeg * r[it + 1].latDeg - r[it + 1].lonDeg * r[it].latDeg }
        val fixed = GeoJson.read(GeoJsonWriter.write(listOf(f))).features[0].geometry as GeoJsonGeometry.Polygon
        assertTrue(area(fixed.rings[0]) > 0); assertTrue(area(fixed.rings[1]) < 0)
        val kept = GeoJson.read(GeoJsonWriter.write(listOf(f), GeoJsonWriteOptions(enforceRightHandRule = false))).features[0].geometry as GeoJsonGeometry.Polygon
        assertTrue(area(kept.rings[0]) < 0); assertTrue(area(kept.rings[1]) > 0)
    }

    @Test fun collectionBboxIsComputedAndValidatedOnRead() {
        val f = GeoJsonFeature.of(GeoJsonGeometry.lineString(listOf(p(-1.0, 2.0, 5.0), p(3.0, -4.0, 7.5))))
        val doc = GeoJson.read(GeoJsonWriter.write(listOf(f), GeoJsonWriteOptions(writeBbox = true)))
        assertEquals(listOf(-1.0, -4.0, 5.0, 3.0, 2.0, 7.5), doc.bbox()!!.toList())
        // Antimeridian-crossing west > east is legal; south > north is not; wrong length is not.
        assertEquals(170.0, GeoJson.read("""{"type":"FeatureCollection","bbox":[170,-10,-170,10],"features":[]}""").bbox()!![0], 0.0)
        assertThrows(IllegalArgumentException::class.java) { GeoJson.read("""{"type":"FeatureCollection","bbox":[0,10,1,-10],"features":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { GeoJson.read("""{"type":"FeatureCollection","bbox":[0,1,2],"features":[]}""") }
    }

    @Test fun foreignMembersCannotReplaceGeoJsonMembersAndPropertiesMustBeObjects() {
        val g = GeoJsonGeometry.point(p(0.0, 0.0))
        val bad = GeoJsonFeature(null, g, null, false, null, """{"geometry":1}""")
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriter.write(listOf(bad)) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriter.write(emptyList(), foreignMembersJson = """{"features":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriter.write(listOf(GeoJsonFeature.of(g, propertiesJson = "[1]"))) }
        val ok = GeoJsonWriter.write(emptyList(), foreignMembersJson = """{"z":"a\"b","a":{"k":[1,true,null]}}""")
        assertEquals("""{"type":"FeatureCollection","features":[],"a":{"k":[1,true,null]},"z":"a\"b"}""", ok)
    }

    @Test fun buildersRejectInvalidGeometry() {
        assertThrows(IllegalArgumentException::class.java) { GeoJsonPosition.of(181.0, 0.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonPosition.of(0.0, 0.0, Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonGeometry.lineString(listOf(p(0.0, 0.0))) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonGeometry.polygon(listOf(listOf(p(0.0, 0.0), p(1.0, 0.0), p(1.0, 1.0), p(0.0, 1.0)))) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonGeometry.polygon(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonFeature.of(null, id = "x", idIsNumber = true) }
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriteOptions(coordinateDecimals = 16) }
    }

    private fun P(lon: Double, lat: Double) = GeoJsonPosition.of(lon, lat)

    @Test fun roundingThatCollapsesGeometryIsRefusedNotWritten() {
        val opts = GeoJsonWriteOptions(coordinateDecimals = 6)
        // 1e-8° apart: one point at 6 decimals.
        val line = GeoJsonFeature.of(GeoJsonGeometry.lineString(listOf(P(-77.0, 40.0), P(-77.00000001, 40.00000001))))
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriter.write(listOf(line), opts) }
        // A 1 mm triangle: zero area at 6 decimals.
        val tiny = listOf(P(-77.0, 40.0), P(-77.00000001, 40.0), P(-77.0, 40.00000001), P(-77.0, 40.0))
        assertThrows(IllegalArgumentException::class.java) { GeoJsonWriter.write(listOf(GeoJsonFeature.of(GeoJsonGeometry.polygon(listOf(tiny)))), opts) }
        // At 9 decimals both survive and read back.
        val out = GeoJsonWriter.write(listOf(line, GeoJsonFeature.of(GeoJsonGeometry.polygon(listOf(tiny)))))
        assertEquals(2, GeoJson.read(out).features.size)
    }

    @Test fun windingIsDecidedOnTheRoundedRing() {
        // Random triangles a few 1e-6° across, written at 6 decimals: rounding often flips or flattens them. Every ring
        // written must read back without a right-hand-rule warning; flattened ones must be refused.
        val rnd = Random(42); var written = 0; var refused = 0
        repeat(3000) {
            val pts = List(3) { P(rnd.nextDouble(-3e-6, 3e-6), rnd.nextDouble(-3e-6, 3e-6)) }
            val f = GeoJsonFeature.of(GeoJsonGeometry.polygon(listOf(pts + pts[0])))
            val out = runCatching { GeoJsonWriter.write(listOf(f), GeoJsonWriteOptions(coordinateDecimals = 6)) }.getOrNull()
            if (out == null) { refused++; return@repeat }
            written++
            val doc = GeoJson.read(out)
            assertTrue(doc.warnings.toString(), doc.warnings.none { it.contains("right-hand") })
        }
        assertTrue("written $written refused $refused", written > 500 && refused > 100)
    }

    @Test fun collectionBboxCrossesTheAntimeridianWhenThatIsSmaller() {
        val pts = listOf(179.5, -179.8, 179.9, -179.2).map { GeoJsonFeature.of(GeoJsonGeometry.point(P(it, -17.0))) }
        val b = GeoJson.read(GeoJsonWriter.write(pts, GeoJsonWriteOptions(writeBbox = true))).bbox()!!
        assertEquals(179.5, b[0], 0.0); assertEquals(-179.2, b[2], 0.0)   // west > east: 0.7° wide, not 358.7°
        val normal = listOf(-77.5, -76.0, -77.0).map { GeoJsonFeature.of(GeoJsonGeometry.point(P(it, 40.0))) }
        val n = GeoJson.read(GeoJsonWriter.write(normal, GeoJsonWriteOptions(writeBbox = true))).bbox()!!
        assertEquals(-77.5, n[0], 0.0); assertEquals(-76.0, n[2], 0.0)
        assertEquals(Pair(10.0, 10.0), GeoJsonWriter.longitudeInterval(listOf(10.0)))
        assertEquals(Pair(180.0, 180.0), GeoJsonWriter.longitudeInterval(listOf(180.0, -180.0))) // the same meridian
    }
}
