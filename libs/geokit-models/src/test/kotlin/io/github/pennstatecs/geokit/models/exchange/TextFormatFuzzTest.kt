package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Bounded deterministic fuzzing of the text readers (GeoJSON, LandXML with surfaces, spirals and profiles, and the
 * underlying bounded JSON and XML parsers). Contract, as for [GeometryFuzzTest]: every case returns a result or throws
 * IllegalArgumentException; any other Throwable fails with its seed and case number. Accepted GeoJSON must also survive
 * a write/read round trip with the same feature count, and accepted LandXML alignments must convert to 3D or return null.
 * Seeds 0x7E57_0001 (GeoJSON), 0x7E57_0002 (LandXML), 0x7E57_0003 (adversarial structure).
 */
class TextFormatFuzzTest {
    companion object { const val CASES_GEOJSON = 6000; const val CASES_LANDXML = 6000; const val MAX_CASE_MS = 2000L }

    private var accepted = 0; private var rejected = 0
    private fun <T> accept(label: String, block: () -> T): T? {
        val t0 = System.nanoTime()
        val r = try { block().also { accepted++ } } catch (e: IllegalArgumentException) { rejected++; null } catch (t: Throwable) {
            throw AssertionError("$label: unexpected ${t.javaClass.name}: ${t.message}", t)
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("$label took $ms ms", ms <= MAX_CASE_MS)
        return r
    }

    private val geoJsonCorpus = listOf(
        """{"type":"FeatureCollection","bbox":[-78,40,-77,41],"name":"x","features":[{"type":"Feature","id":1,"geometry":{"type":"Point","coordinates":[-77.5,40.5,300]},"properties":{"a":[1,{"b":null}]}},{"type":"Feature","id":"s","geometry":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,0]],[[0.1,0.1],[0.2,0.1],[0.2,0.2],[0.1,0.1]]]},"properties":null,"extra":true}]}""",
        """{"type":"Feature","geometry":{"type":"GeometryCollection","geometries":[{"type":"MultiLineString","coordinates":[[[1,2],[3,4]],[[5,6],[7,8,9]]]},{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[0,1],[0,0]]]]}]},"properties":{}}""",
        """{"type":"MultiPoint","coordinates":[[179.9,89.9],[-180,-90,-1e3]]}""",
    )

    private val tokens = listOf("{", "}", "[", "]", ",", ":", "\"", "null", "true", "1e309", "-0", "NaN", "\"type\"", "\"Feature\"",
        "\"coordinates\"", "[[[[[[[[", "\\u0000", "\\ud800", "1.7976931348623157e308", "\"bbox\":[1,2]", "\"id\":{}")

    private fun mutate(s: String, r: Random): String {
        val b = StringBuilder(s)
        repeat(1 + r.nextInt(4)) {
            if (b.isEmpty()) return b.toString()
            val i = r.nextInt(b.length)
            when (r.nextInt(6)) {
                0 -> b.setCharAt(i, (32 + r.nextInt(95)).toChar())
                1 -> b.deleteCharAt(i)
                2 -> b.insert(i, tokens[r.nextInt(tokens.size)])
                3 -> b.setLength(i)                                   // truncate
                4 -> { val j = minOf(b.length, i + 1 + r.nextInt(20)); b.insert(i, b.substring(i, j)) } // duplicate a span
                else -> { val j = minOf(b.length, i + 1 + r.nextInt(30)); b.delete(i, j) }
            }
        }
        return b.toString()
    }

    @Test(timeout = 300_000) fun geoJsonReaderAndWriterNeverCrash() {
        val r = Random(0x7E570001)
        for (c in 0 until CASES_GEOJSON) {
            val text = mutate(geoJsonCorpus[c % geoJsonCorpus.size], r)
            val doc = accept("GeoJSON case $c") { GeoJson.read(text, 1 shl 20) } ?: continue
            // What the reader accepts, the writer must write and the reader re-read with the same features.
            val back = accept("GeoJSON round trip $c") { GeoJson.read(GeoJsonWriter.write(doc)) }
                ?: throw AssertionError("GeoJSON case $c: accepted document did not round-trip: $text")
            assertEquals("case $c", doc.features.size, back.features.size)
        }
        println("FUZZ geojson cases=$CASES_GEOJSON accepted=$accepted rejected=$rejected")
        assertTrue(accepted > 50 && rejected > 1000)   // the corpus mutations exercise both paths
    }

    private val landXmlCorpus = listOf(
        """<?xml version="1.0"?><LandXML version="1.2"><Units><Metric linearUnit="meter"/></Units>
<CgPoints><CgPoint name="A">4000 5000 300</CgPoint></CgPoints>
<Surfaces><Surface name="EG"><Definition surfType="TIN"><Pnts><P id="1">5000 2000 300</P><P id="2">5000 2002 300.2</P><P id="3">5002 2002 300.2</P><P id="4">5002 2000 300</P></Pnts><Faces><F>1 2 3</F><F>1 3 4</F></Faces></Definition></Surface></Surfaces>
<Alignments><Alignment name="M" staStart="0"><CoordGeom><Line><Start>5000 1000</Start><End>5000 1100</End></Line><Spiral length="50" radiusStart="INF" radiusEnd="200" rot="ccw" spiType="clothoid"><Start>5000 1100</Start><PI>5000 1133.36</PI><End>5002.08101 1149.92193</End></Spiral></CoordGeom>
<Profile><ProfAlign name="FG"><PVI>0 50</PVI><ParaCurve length="20">60 52</ParaCurve><PVI>150 50</PVI></ProfAlign></Profile></Alignment></Alignments></LandXML>""",
        """<LandXML><Units><Imperial linearUnit="USSurveyFoot"/></Units><CoordinateSystem epsgCode="2271"/><CgPoints><CgPoint>1 2 3</CgPoint><CgPoint name="B">1e308 -1e308</CgPoint></CgPoints></LandXML>""",
    )
    private val xmlTokens = listOf("<", ">", "/>", "</", "&amp;", "&#0;", "&#x110000;", "&lt;", "<![CDATA[", "]]>", "<!--", "-->",
        "<!DOCTYPE x [<!ENTITY a \"aaaa\">]>", "&a;", "<?pi?>", " id=\"1\"", " id=\"1\" id=\"2\"", "INF", "NaN", "1e999", "<F>1 1 1</F>", "<P id=\"1\">0 0 0</P>")

    private fun mutateXml(s: String, r: Random): String {
        val b = StringBuilder(s)
        repeat(1 + r.nextInt(4)) {
            if (b.isEmpty()) return b.toString()
            val i = r.nextInt(b.length)
            when (r.nextInt(5)) {
                0 -> b.setCharAt(i, (32 + r.nextInt(95)).toChar())
                1 -> b.insert(i, xmlTokens[r.nextInt(xmlTokens.size)])
                2 -> b.setLength(i)
                3 -> { val j = minOf(b.length, i + 1 + r.nextInt(40)); b.delete(i, j) }
                else -> { val j = minOf(b.length, i + 1 + r.nextInt(40)); b.insert(i, b.substring(i, j)) }
            }
        }
        return b.toString()
    }

    @Test(timeout = 300_000) fun landXmlReaderNeverCrashes() {
        val r = Random(0x7E570002)
        var surfaces = 0; var alignments = 0
        for (c in 0 until CASES_LANDXML) {
            val text = mutateXml(landXmlCorpus[c % landXmlCorpus.size], r)
            val d = accept("LandXML case $c") { LandXml.read(text, XmlLimits(maxChars = 1 shl 20, maxElements = 50_000)) } ?: continue
            surfaces += d.surfaces.size
            for (a in d.alignments) {
                // Conversion and evaluation of whatever was accepted must also only fail with IllegalArgumentException.
                val a3 = accept("LandXML alignment $c") { a.toAlignment3D() } ?: continue
                alignments++
                accept("LandXML sample $c") { a3.sample(5.0) }
            }
            for (s in d.surfaces) accept("LandXML surface $c") { s.validation }
        }
        println("FUZZ landxml cases=$CASES_LANDXML accepted=$accepted rejected=$rejected surfaces=$surfaces alignments3d=$alignments")
        assertTrue(surfaces > 40 && alignments > 25)   // observed 73 and 55: mutations must keep exercising the deep paths
    }

    @Test(timeout = 120_000) fun adversarialStructureIsRejectedCheaply() {
        val deepJson = "[".repeat(100_000) + "]".repeat(100_000)
        accept("deep JSON") { BoundedJson.parseObject("{\"a\":$deepJson}", 1 shl 20) }
        accept("deep GeoJSON") { GeoJson.read("{\"type\":\"Point\",\"coordinates\":$deepJson}") }
        val deepXml = "<a>".repeat(100_000) + "</a>".repeat(100_000)
        assertTrue(accept("deep XML") { BoundedXml.parse(deepXml) } == null)
        val laughs = """<?xml version="1.0"?><!DOCTYPE lolz [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;&lol;&lol;">]><LandXML>&lol2;</LandXML>"""
        assertTrue(accept("entity expansion") { LandXml.read(laughs) } == null)
        val xxe = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]><LandXML>&e;</LandXML>"""
        assertTrue(accept("external entity") { LandXml.read(xxe) } == null)
        // Many elements beyond the limit, wide attributes, huge numbers.
        assertTrue(accept("element budget") { BoundedXml.parse("<r>" + "<e/>".repeat(60_000) + "</r>", XmlLimits(maxElements = 50_000)) } == null)
        assertTrue(accept("attribute budget") { BoundedXml.parse("<r " + (0 until 100).joinToString(" ") { "a$it=\"1\"" } + "/>") } == null)
        accept("huge number") { GeoJson.read("""{"type":"Point","coordinates":[1${"0".repeat(5000)},0]}""") }
        // A TIN whose faces reference missing points, and one with a self-referencing face.
        val badTin = """<LandXML><Surfaces><Surface name="S"><Definition surfType="TIN"><Pnts><P id="1">0 0 0</P></Pnts><Faces><F>1 2 3</F><F>1 1 1</F></Faces></Definition></Surface></Surfaces></LandXML>"""
        accept("bad TIN") { LandXml.read(badTin) }
        // Duplicate member names in JSON.
        accept("duplicate keys") { GeoJson.read("""{"type":"Point","type":"LineString","coordinates":[0,0]}""") }
    }
}
