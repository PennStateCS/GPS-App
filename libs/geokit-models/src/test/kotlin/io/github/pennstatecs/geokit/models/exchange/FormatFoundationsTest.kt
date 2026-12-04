package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.georef.ModelLengthUnit
import io.github.pennstatecs.geokit.survey.HorizontalElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class BoundedXmlTest {
    private fun bad(xml: String, limits: XmlLimits = XmlLimits()) =
        assertThrows(IllegalArgumentException::class.java) { BoundedXml.parse(xml, limits) }

    @Test fun parsesElementsAttributesTextAndEntities() {
        val r = BoundedXml.parse("﻿<?xml version=\"1.0\"?><!-- c --><a:Root xmlns:a=\"u\" a:k='v &amp; w'><b>1 &lt; 2 &#x41;&#66;</b><![CDATA[<raw>]]><c/></a:Root>  ")
        assertEquals("Root", r.name); assertEquals("v & w", r.attribute("k"))
        assertEquals("1 < 2 AB", r.child("b")!!.text); assertEquals("<raw>", r.text); assertEquals(listOf("b", "c"), r.children.map { it.name })
    }

    @Test fun rejectsDtdsEntitiesAndMalformedInput() {
        // XXE and entity expansion cannot happen: any DOCTYPE is refused before an entity could be declared.
        bad("<!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><r>&x;</r>")
        bad("<!DOCTYPE r [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;&a;\">]><r>&b;</r>")
        bad("<r>&nbsp;</r>"); bad("<r>&#0;</r>"); bad("<r>&#xD800;</r>"); bad("<r>&amp</r>")
        bad("<r a='1' a='2'/>"); bad("<r><s></r></s>"); bad("<r>"); bad("<r/><s/>"); bad("text<r/>"); bad("<r a='<'/>"); bad("<r a=1/>")
        bad(""); bad("<r a='1'b='2'/>")
    }

    @Test fun enforcesLimitsIteratively() {
        bad("<r/>".padEnd(100), XmlLimits(maxChars = 50))
        val deep = "<a>".repeat(100_000) + "</a>".repeat(100_000)   // would overflow a recursive parser
        bad(deep, XmlLimits(maxChars = deep.length))
        assertEquals("a", BoundedXml.parse("<a>".repeat(64) + "</a>".repeat(64)).name)
        bad("<r>" + "<e/>".repeat(11) + "</r>", XmlLimits(maxElements = 10))
        bad("<r " + (0 until 5).joinToString(" ") { "a$it='1'" } + "/>", XmlLimits(maxAttributesPerElement = 4))
    }
}

class LandXmlTest {
    private val doc = """<?xml version="1.0" encoding="UTF-8"?>
        <LandXML xmlns="http://www.landxml.org/schema/LandXML-1.2" version="1.2">
          <Units><Imperial linearUnit="USSurveyFoot" areaUnit="squareFoot" volumeUnit="cubicFeet" angularUnit="decimal degrees"/></Units>
          <CoordinateSystem epsgCode="2271" horizontalDatum="NAD83" verticalDatum="NAVD88"/>
          <CgPoints><CgPoint name="CP1" code="IPF">1000.0 2000.0 350.5</CgPoint><CgPoint name="CP2">1100 2100</CgPoint></CgPoints>
          <Alignments>
            <Alignment name="Main" staStart="100" length="257.0796">
              <CoordGeom>
                <Line length="100"><Start>0 0</Start><End>100 0</End></Line>
                <Curve rot="cw" radius="100" length="157.0796"><Start>100 0</Start><Center>100 100</Center><End>200 100</End></Curve>
              </CoordGeom>
              <Profile><ProfAlign name="FG"><PVI>100 50</PVI><ParaCurve length="40">200 52</ParaCurve><PVI>357.0796 50</PVI></ProfAlign></Profile>
            </Alignment>
            <Alignment name="WithSpiral"><CoordGeom><Line><Start>0 0</Start><End>0 10</End></Line><Spiral length="10"/></CoordGeom></Alignment>
          </Alignments>
        </LandXML>"""
    private val ft = 1200.0 / 3937.0

    @Test fun readsPointsAlignmentsAndProfilesInMetres() {
        val d = LandXml.read(doc)
        assertEquals(ModelLengthUnit.US_SURVEY_FOOT, d.sourceUnit); assertEquals("2271", d.coordinateSystem["epsgCode"])
        val p = d.points[0]
        assertEquals(1000 * ft, p.northM, 1e-12); assertEquals(2000 * ft, p.eastM, 1e-12); assertEquals(350.5 * ft, p.elevationM!!, 1e-12); assertEquals("IPF", p.code)
        assertNull(d.points[1].elevationM)
        val main = d.alignments[0]
        assertTrue(main.isComplete)
        val h = main.horizontal!!
        // "N E" order: the line runs north 100 ft from the origin; the centre lies east of it, so the curve turns right.
        assertEquals(0.0, h.elements[0].end.eastM, 1e-12); assertEquals(100 * ft, h.elements[0].end.northM, 1e-12)
        val arc = h.elements[1] as HorizontalElement.Arc
        assertTrue(arc.clockwise); assertEquals(100 * ft, arc.radiusM, 1e-9); assertEquals(50 * PI * ft, arc.lengthM, 1e-9)
        assertTrue(h.discontinuities.isEmpty()); assertEquals(100 * ft, h.startStationM, 1e-12)
        val prof = main.profile!!
        assertEquals(52 * ft - 20 * ft * (2.0 / 100), prof.elevationAt(180 * ft), 1e-9)   // BVC elevation: PVI − g₁·L/2
        val spiral = d.alignments[1]
        assertEquals(listOf("Spiral"), spiral.unsupported); assertFalse(spiral.isComplete)
    }

    @Test fun rejectsInconsistentOrUnsafeInput() {
        fun bad(x: String) = assertThrows(IllegalArgumentException::class.java) { LandXml.read(x) }
        bad(doc.replace("radius=\"100\"", "radius=\"101\""))                       // stated radius disagrees with geometry
        bad(doc.replace("<End>200 100</End>", "<End>200 100.5</End>"))              // end not on the circle
        bad(doc.replace("rot=\"cw\" ", ""))
        bad(doc.replace("rot=\"cw\"", "rot=\"ccw\""))                                 // wrong direction: length no longer matches
        bad(doc.replace("USSurveyFoot", "chain")); bad(doc.replace("1000.0 2000.0", "1000.0 0x1p3")); bad(doc.replace("1000.0 2000.0", "NaN 1"))
        bad("<!DOCTYPE LandXML [<!ENTITY e SYSTEM \"http://example.invalid/\">]><LandXML>&e;</LandXML>")
        bad("<Other/>")
        val noUnits = LandXml.read("<LandXML><CgPoints><CgPoint name=\"a\">1 2 3</CgPoint></CgPoints></LandXML>")
        assertEquals(ModelLengthUnit.METRE, noUnits.sourceUnit); assertEquals(1, noUnits.warnings.size)
    }
}

class GeoJsonTest {
    @Test fun readsFeaturesAndGeometries() {
        val d = GeoJson.read("""{"type":"FeatureCollection","features":[
            {"type":"Feature","id":7,"geometry":{"type":"Point","coordinates":[-77.86,40.79,350.2]},"properties":{"name":"BM 1"}},
            {"type":"Feature","id":"p","geometry":{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1],[0,0]],[[0.2,0.2],[0.2,0.8],[0.8,0.8],[0.2,0.2]]]},"properties":null},
            {"type":"Feature","geometry":null,"properties":{}},
            {"type":"Feature","geometry":{"type":"GeometryCollection","geometries":[{"type":"LineString","coordinates":[[1,2],[3,4]]}]},"properties":{}}]}""")
        assertEquals(4, d.features.size); assertTrue(d.warnings.isEmpty())
        val pt = d.features[0].geometry as GeoJsonGeometry.Point
        assertEquals(-77.86, pt.position.lonDeg, 0.0); assertEquals(350.2, pt.position.heightM!!, 0.0)
        assertEquals("7", d.features[0].id); assertTrue(d.features[0].propertiesJson!!.contains("BM 1"))
        assertEquals(2, (d.features[1].geometry as GeoJsonGeometry.Polygon).rings.size); assertNull(d.features[1].propertiesJson)
        assertNull(d.features[2].geometry)
        assertTrue((d.features[3].geometry as GeoJsonGeometry.GeometryCollection).geometries.single() is GeoJsonGeometry.LineString)
        assertTrue(GeoJson.read("""{"type":"Point","coordinates":[1,2]}""").features.single().geometry is GeoJsonGeometry.Point)
    }

    @Test fun warnsWhereRfcSaysNotToReject() {
        val cw = GeoJson.read("""{"type":"Polygon","coordinates":[[[0,0],[0,1],[1,1],[0,0]]]}""")
        assertTrue(cw.warnings.single().contains("right-hand"))
        assertTrue(GeoJson.read("""{"type":"Point","coordinates":[1,2,3,4]}""").warnings.single().contains("dropped"))
        assertTrue(GeoJson.read("""{"type":"LineString","coordinates":[[179,0],[-179,0]]}""").warnings.single().contains("antimeridian"))
        assertTrue(GeoJson.read("""{"type":"Point","coordinates":[1,2],"crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:OGC:1.3:CRS84"}}}""").warnings.single().contains("CRS84"))
    }

    @Test fun rejectsInvalidAndProjectedInput() {
        fun bad(s: String) = assertThrows(IllegalArgumentException::class.java) { GeoJson.read(s) }
        bad("""{"type":"Point","coordinates":[512345.6,4567890.1]}""")                     // projected coordinates
        bad("""{"type":"Point","coordinates":[1,2],"crs":{"type":"name","properties":{"name":"EPSG:2271"}}}""")
        bad("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[1,1],[0,1]]]}""")             // not closed
        bad("""{"type":"Polygon","coordinates":[[[0,0],[1,0],[0,0]]]}""")                   // too few positions
        bad("""{"type":"LineString","coordinates":[[0,0]]}""")
        bad("""{"type":"Point","coordinates":[1]}"""); bad("""{"type":"Point","coordinates":["1",2]}""")
        bad("""{"type":"Circle","coordinates":[1,2]}"""); bad("""{"coordinates":[1,2]}""")
        bad("""{"type":"Feature","properties":{}}""")                                       // geometry member required
        bad("""{"type":"Point","type":"Point","coordinates":[1,2]}""")                      // duplicate member
        assertThrows(IllegalArgumentException::class.java) { GeoJson.read("""{"type":"Point","coordinates":[1,2]}""", maxChars = 10) }
    }
}
