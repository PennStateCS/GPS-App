package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.terrain.TerrainSurface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LandXmlSurfaceTest {
    private fun doc(body: String, unit: String = "meter") =
        """<?xml version="1.0"?><LandXML version="1.2"><Units><Metric linearUnit="$unit"/></Units><Surfaces>$body</Surfaces></LandXML>"""

    /** A 2×2 m square at elevation z = 100 + 0.1·east, split into two faces; LandXML "N E Z" order. */
    private val square = """<Surface name="EG"><Definition surfType="TIN"><Pnts>
        <P id="1">5000 2000 300</P><P id="2">5000 2002 300.2</P><P id="3">5002 2002 300.2</P><P id="4">5002 2000 300</P>
        </Pnts><Faces><F>1 2 3</F><F>1 3 4</F></Faces></Definition></Surface>"""

    @Test fun readsPointsInNorthingEastingOrderAndOrientsFacesUpward() {
        val d = LandXml.read(doc(square))
        val s = d.surfaces.single()
        assertEquals("EG", s.name); assertEquals(4, s.mesh.vertexCount); assertEquals(2, s.mesh.triangleCount)
        val v1 = s.mesh.vertex(1) // id 2: N 5000, E 2002
        assertEquals(2002.0, v1.x, 0.0); assertEquals(5000.0, v1.y, 0.0); assertEquals(300.2, v1.z, 1e-12)
        assertEquals(listOf(1, 2, 3, 4), s.pointIds().toList())
        // "1 2 3" runs east then north: already counter-clockwise in (E, N), so nothing is reversed...
        assertEquals(0, s.flippedFaceCount)
        // ...while the opposite winding is reversed so normals point up.
        val reversed = LandXml.read(doc(square.replace("<F>1 2 3</F><F>1 3 4</F>", "<F>3 2 1</F><F>4 3 1</F>"))).surfaces.single()
        assertEquals(2, reversed.flippedFaceCount)
        val idx = s.mesh.indices(); val v = s.mesh.vertices()
        for (t in 0 until 2) {
            val a = idx[3 * t]; val b = idx[3 * t + 1]; val c = idx[3 * t + 2]
            val cross = (v[3 * b] - v[3 * a]) * (v[3 * c + 1] - v[3 * a + 1]) - (v[3 * b + 1] - v[3 * a + 1]) * (v[3 * c] - v[3 * a])
            assertTrue(cross > 0)
        }
        assertTrue(s.validation.isUsableAsTerrain); assertEquals(4, s.validation.boundaryEdges)
        // Usable as terrain: elevation at the centre is 300.1.
        val ts = TerrainSurface(s.mesh, 1)
        assertEquals(300.1, ts.elevation(2001.0, 5001.0, true)!!.elevationM, 1e-9)
    }

    @Test fun convertsUnits() {
        val s = LandXml.read(doc(square, "USSurveyFoot")).surfaces.single()
        assertEquals(2002.0 * 1200.0 / 3937.0, s.mesh.vertex(1).x, 1e-9)
    }

    @Test fun excludesInvisibleDegenerateAndDuplicateFacesAndCountsThem() {
        val body = """<Surface name="S"><Definition surfType="TIN"><Pnts>
            <P id="10">0 0 1</P><P id="20">0 10 1</P><P id="30">10 10 1</P><P id="40">10 0 1</P><P id="50">5 5 1</P><P id="60">0 20 1</P>
            </Pnts><Faces><F>10 20 30</F><F i="1">10 30 40</F><F>10 10 30</F><F>30 20 10</F><F>10 50 30</F><F>40 30 10</F></Faces></Definition></Surface>"""
        val s = LandXml.read(doc(body)).surfaces.single()
        val v = s.validation
        assertEquals(6, v.faceCount); assertEquals(1, v.invisibleFaces); assertEquals(1, v.duplicateFaces)
        // "10 10 30" repeats a vertex; "10 50 30" is collinear in plan (zero area).
        assertEquals(2, v.degenerateFaces); assertEquals(2, v.keptFaces); assertEquals(2, s.mesh.triangleCount)
        assertEquals(2, v.unreferencedPoints) // 50 (only in a degenerate face) and 60
        assertTrue(v.warnings.any { "invisible" in it })
    }

    @Test fun reportsNonManifoldAndFoldedEdges() {
        // Three faces on one edge (1-2): non-manifold.
        val fan = """<Surface name="F"><Definition surfType="TIN"><Pnts>
            <P id="1">0 0 0</P><P id="2">0 10 0</P><P id="3">10 5 0</P><P id="4">-10 5 0</P><P id="5">5 5 3</P>
            </Pnts><Faces><F>1 2 3</F><F>1 2 4</F><F>1 2 5</F></Faces></Definition></Surface>"""
        val f = LandXml.read(doc(fan)).surfaces.single().validation
        assertEquals(1, f.nonManifoldEdges); assertFalse(f.isUsableAsTerrain)
        // Two faces on the same side of their shared edge overlap in plan: a fold.
        val fold = """<Surface name="G"><Definition surfType="TIN"><Pnts>
            <P id="1">0 0 0</P><P id="2">0 10 0</P><P id="3">10 5 0</P><P id="4">5 5 2</P>
            </Pnts><Faces><F>1 2 3</F><F>1 2 4</F></Faces></Definition></Surface>"""
        val g = LandXml.read(doc(fold)).surfaces.single().validation
        assertEquals(1, g.foldedEdges); assertFalse(g.isUsableAsTerrain)
    }

    @Test fun rejectsMalformedSurfaces() {
        fun bad(points: String, faces: String) = assertThrows(IllegalArgumentException::class.java) {
            LandXml.read(doc("""<Surface name="B"><Definition surfType="TIN"><Pnts>$points</Pnts><Faces>$faces</Faces></Definition></Surface>"""))
        }
        val ok = """<P id="1">0 0 0</P><P id="2">0 1 0</P><P id="3">1 0 0</P>"""
        bad("""<P id="1">0 0 0</P><P id="1">0 1 0</P><P id="3">1 0 0</P>""", "<F>1 1 3</F>") // duplicate id
        bad("""<P id="0">0 0 0</P><P id="2">0 1 0</P><P id="3">1 0 0</P>""", "<F>0 2 3</F>") // non-positive id
        bad("""<P>0 0 0</P>""", "<F>1 2 3</F>") // missing id
        bad("""<P id="1">0 0</P><P id="2">0 1 0</P><P id="3">1 0 0</P>""", "<F>1 2 3</F>") // no elevation
        bad("""<P id="1">0 0 NaN</P><P id="2">0 1 0</P><P id="3">1 0 0</P>""", "<F>1 2 3</F>") // not a decimal
        bad(ok, "<F>1 2 4</F>") // missing reference
        bad(ok, "<F>1 2</F>") // two ids
        bad(ok, "<F>1 2 x</F>") // not an id
        bad(ok, "<F>1 1 2</F>") // nothing usable
        bad(ok, "") // no faces
    }

    @Test fun skipsNonTinSurfacesWithAWarning() {
        val d = LandXml.read(doc("""<Surface name="Grid"><Definition surfType="grid"><Pnts/></Definition></Surface>$square"""))
        assertEquals(1, d.surfaces.size); assertTrue(d.warnings.any { "surfType=grid" in it })
    }

    @Test fun randomTinsRoundTripTheirVerticesAndKeepEveryValidFace() {
        val r = Random(42)
        repeat(20) {
            val n = 30
            // Points on a jittered grid, triangulated as a regular grid: always a valid TIN.
            val side = 6
            val sb = StringBuilder("<Surface name=\"R\"><Definition surfType=\"TIN\"><Pnts>")
            val pts = ArrayList<DoubleArray>()
            for (i in 0 until side) for (j in 0 until side) {
                val e = 1000 + i * 10 + r.nextDouble(-2.0, 2.0); val nn = 2000 + j * 10 + r.nextDouble(-2.0, 2.0); val z = r.nextDouble(90.0, 110.0)
                pts += doubleArrayOf(e, nn, z); sb.append("<P id=\"${pts.size}\">$nn $e $z</P>")
            }
            sb.append("</Pnts><Faces>")
            var faces = 0
            for (i in 0 until side - 1) for (j in 0 until side - 1) {
                val a = i * side + j + 1; val b = (i + 1) * side + j + 1; val c = (i + 1) * side + j + 2; val d = i * side + j + 2
                // Alternate winding to exercise orientation normalisation.
                if ((i + j) % 2 == 0) sb.append("<F>$a $b $c</F><F>$a $c $d</F>") else sb.append("<F>$c $b $a</F><F>$d $c $a</F>")
                faces += 2
            }
            sb.append("</Faces></Definition></Surface>")
            val s = LandXml.read(doc(sb.toString())).surfaces.single()
            assertEquals(faces, s.mesh.triangleCount); assertTrue(s.validation.toString(), s.validation.isUsableAsTerrain)
            for ((k, p) in pts.withIndex()) {
                val v = s.mesh.vertex(k); assertEquals(p[0], v.x, 1e-9); assertEquals(p[1], v.y, 1e-9); assertEquals(p[2], v.z, 1e-9)
            }
            assertTrue(n > 0)
        }
    }
}

class LandXmlSpiralTest {
    /** Line, clothoid entry spiral (INF → 300, ccw), written from geometry computed independently of the reader. */
    private fun doc(spiralAttrs: String, endShift: Double = 0.0, piShift: Double = 0.0): String {
        val sp = io.github.pennstatecs.geokit.survey.HorizontalElement.Spiral.entry(1100.0, 5000.0, 90.0, 60.0, 300.0, turnsLeft = true)
        val e = sp.end
        // PI: intersection of the start tangent (north = 5000) with the end tangent.
        val b = Math.toRadians(e.bearingDeg)
        val tBack = (e.northM - 5000.0) / kotlin.math.cos(b)
        val piE = e.eastM - tBack * kotlin.math.sin(b) + piShift
        return """<LandXML><Units><Metric linearUnit="meter"/></Units><Alignments><Alignment name="A" staStart="0"><CoordGeom>
            <Line><Start>5000 1000</Start><End>5000 1100</End></Line>
            <Spiral $spiralAttrs><Start>5000 1100</Start><PI>5000 $piE</PI><End>${e.northM + endShift} ${e.eastM}</End></Spiral>
            </CoordGeom></Alignment></Alignments></LandXML>"""
    }

    @Test fun readsAClothoidSpiralAndChecksItAgainstEndAndPi() {
        val a = LandXml.read(doc("""length="60" radiusStart="INF" radiusEnd="300" rot="ccw" spiType="clothoid"""")).alignments.single()
        assertTrue(a.unsupported.toString(), a.isComplete)
        val h = a.horizontal!!
        assertTrue(h.isContinuous)
        val sp = h.elements[1] as io.github.pennstatecs.geokit.survey.HorizontalElement.Spiral
        assertEquals(0.0, sp.startCurvature, 0.0); assertEquals(1 / 300.0, sp.endCurvature, 1e-15)
        assertEquals(160.0, h.lengthM, 1e-9)
        assertThrows(IllegalArgumentException::class.java) {
            LandXml.read(doc("""length="60" radiusStart="INF" radiusEnd="300" rot="ccw"""", endShift = 0.05))
        }
        assertThrows(IllegalArgumentException::class.java) {
            LandXml.read(doc("""length="60" radiusStart="INF" radiusEnd="300" rot="ccw"""", piShift = 0.5))
        }
        assertThrows(IllegalArgumentException::class.java) { // wrong direction: End no longer matches
            LandXml.read(doc("""length="60" radiusStart="INF" radiusEnd="300" rot="cw""""))
        }
    }

    @Test fun otherSpiralTypesAreListedAsUnsupported() {
        val a = LandXml.read(doc("""length="60" radiusStart="INF" radiusEnd="300" rot="ccw" spiType="bloss"""")).alignments.single()
        assertEquals(listOf("Spiral(spiType=bloss)"), a.unsupported)
    }
}

class LandXmlAlignment3DTest {
    @Test fun combinesHorizontalAndProfile() {
        val x = """<LandXML><Units><Metric linearUnit="meter"/></Units><Alignments><Alignment name="A" staStart="0"><CoordGeom>
            <Line><Start>0 0</Start><End>0 100</End></Line></CoordGeom>
            <Profile><ProfAlign><PVI>0 10</PVI><ParaCurve length="40">50 12</ParaCurve><PVI>100 11</PVI></ProfAlign></Profile>
            </Alignment></Alignments></LandXML>"""
        val a = LandXml.read(x).alignments.single().toAlignment3D()!!
        assertEquals(10.0, a.pointAt(0.0).elevationM, 1e-12)
        assertEquals(0.0, a.pointAt(100.0).northM, 1e-12); assertEquals(100.0, a.pointAt(100.0).eastM, 1e-12)
        val noProfile = LandXml.read(x.replace(Regex("<Profile>.*</Profile>", RegexOption.DOT_MATCHES_ALL), "")).alignments.single()
        assertEquals(null, noProfile.toAlignment3D())
    }
}
