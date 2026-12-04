package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

internal object Solids {
    val cubeV = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 1.0, 0.0, 1.0, 1.0, 1.0, 1.0, 0.0, 1.0, 1.0)
    // Outward counter-clockwise winding: bottom, top, front (y=0), back (y=1), left (x=0), right (x=1).
    val cubeF = intArrayOf(0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2, 0, 4, 7, 0, 7, 3, 1, 2, 6, 1, 6, 5)
    fun cube(scale: Double = 1.0, ox: Double = 0.0, oy: Double = 0.0, oz: Double = 0.0) =
        TriangleMesh(DoubleArray(24) { k -> cubeV[k] * scale + when (k % 3) { 0 -> ox; 1 -> oy; else -> oz } }, cubeF)

    /** L-shaped prism: polygon (0,0),(2,0),(2,1),(1,1),(1,2),(0,2) extruded from z = 0 to 1, outward winding. */
    fun lPrism(): TriangleMesh {
        val poly = listOf(0.0 to 0.0, 2.0 to 0.0, 2.0 to 1.0, 1.0 to 1.0, 1.0 to 2.0, 0.0 to 2.0)
        val v = ArrayList<Double>()
        for (z in listOf(0.0, 1.0)) for ((x, y) in poly) { v.add(x); v.add(y); v.add(z) }
        val tris = listOf(intArrayOf(0, 1, 2), intArrayOf(0, 2, 3), intArrayOf(0, 3, 4), intArrayOf(0, 4, 5))
        val f = ArrayList<Int>()
        for (t in tris) { f.add(t[0] + 6); f.add(t[1] + 6); f.add(t[2] + 6); f.add(t[0]); f.add(t[2]); f.add(t[1]) }
        for (i in 0 until 6) { val j = (i + 1) % 6; f.addAll(listOf(i, j, j + 6, i, j + 6, i + 6)) }
        return TriangleMesh(v.toDoubleArray(), f.toIntArray())
    }
    fun insideL(p: MeshPoint) = p.z > 0 && p.z < 1 && ((p.x > 0 && p.x < 2 && p.y > 0 && p.y < 1) || (p.x > 0 && p.x < 1 && p.y > 0 && p.y < 2))
}

class MeshTopologyTest {
    private fun with(faces: IntArray, v: DoubleArray = Solids.cubeV) = MeshTopologyAnalysis.analyze(TriangleMesh(v, faces))

    @Test fun closedCube() {
        val r = MeshTopologyAnalysis.analyze(Solids.cube())
        assertTrue(r.isClosed); assertTrue(r.isConsistentlyWound); assertTrue(r.supportsInsideOutside)
        assertEquals(18, r.manifoldEdgeCount); assertEquals(0, r.boundaryEdgeCount); assertEquals(1, r.componentCount)
        assertEquals(1.0, r.signedVolume!!, 1e-15); assertEquals(true, r.orientable)
    }

    @Test fun openReversedDuplicateDegenerate() {
        val open = with(Solids.cubeF.copyOfRange(0, 30) + Solids.cubeF.copyOfRange(36, 36))   // drop the right face
        assertFalse(open.isClosed); assertEquals(4, open.boundaryEdgeCount); assertNull(open.signedVolume)
        assertTrue(open.isConsistentlyWound)   // consistently wound open surface
        val reversed = Solids.cubeF.copyOf().also { it[7] = 6; it[8] = 5 }   // top triangle (4,5,6) → (4,6,5)
        val rr = with(reversed)
        assertEquals(3, rr.inconsistentEdgeCount); assertTrue(rr.isClosed); assertFalse(rr.supportsInsideOutside)
        assertEquals(true, rr.orientable); assertNull(rr.signedVolume)
        val dup = with(Solids.cubeF + intArrayOf(5, 6, 4))
        assertEquals(1, dup.duplicateFaceCount); assertEquals(listOf(12), dup.duplicateFaces); assertFalse(dup.supportsInsideOutside)
        val degenerate = with(Solids.cubeF + intArrayOf(0, 1, 1))
        assertEquals(1, degenerate.degenerateFaceCount); assertTrue(degenerate.isClosed)
        val collinear = MeshTopologyAnalysis.analyze(TriangleMesh(doubleArrayOf(0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 2.0, 0.0, 0.0), intArrayOf(0, 1, 2)))
        assertEquals(1, collinear.degenerateFaceCount); assertEquals(0, collinear.componentCount); assertFalse(collinear.isClosed)
    }

    @Test fun componentsNonManifoldAndIsolated() {
        val two = TriangleMesh(Solids.cubeV + Solids.cubeV.mapIndexed { k, x -> if (k % 3 == 0) x + 5 else x },
            Solids.cubeF + Solids.cubeF.map { it + 8 })
        val r2 = MeshTopologyAnalysis.analyze(two)
        assertEquals(2, r2.componentCount); assertTrue(r2.isClosed); assertEquals(2.0, r2.signedVolume!!, 1e-14)
        val fin = with(Solids.cubeF + intArrayOf(0, 1, 8), Solids.cubeV + doubleArrayOf(0.5, -1.0, 0.0))
        assertEquals(1, fin.nonManifoldEdgeCount); assertNull(fin.orientable); assertFalse(fin.isClosed)
        val iso = with(Solids.cubeF, Solids.cubeV + doubleArrayOf(9.0, 9.0, 9.0))
        assertEquals(1, iso.isolatedVertexCount)
    }

    @Test fun seamDuplicatedVerticesNeedWelding() {
        // Each face has its own four vertices (common in exported meshes): index topology is open.
        val v = ArrayList<Double>(); val f = ArrayList<Int>()
        val r = Random(4)
        for (q in 0 until 6) {
            val tri1 = Solids.cubeF.copyOfRange(q * 6, q * 6 + 3); val tri2 = Solids.cubeF.copyOfRange(q * 6 + 3, q * 6 + 6)
            val corners = (tri1.toList() + tri2.toList()).distinct()
            val local = corners.associateWith { v.size / 3 + corners.indexOf(it) }
            for (c in corners) for (k in 0..2) v.add(Solids.cubeV[c * 3 + k] + (r.nextDouble() - 0.5) * 2e-9)
            for (i in tri1 + tri2) f.add(local.getValue(i))
        }
        val mesh = TriangleMesh(v.toDoubleArray(), f.toIntArray())
        val byIndex = MeshTopologyAnalysis.analyze(mesh)
        assertFalse(byIndex.isClosed); assertEquals(24, byIndex.boundaryEdgeCount); assertEquals(6, byIndex.componentCount)
        val welded = MeshTopologyAnalysis.analyze(mesh, weldToleranceM = 1e-6)
        assertTrue(welded.isClosed); assertTrue(welded.supportsInsideOutside); assertEquals(1.0, welded.signedVolume!!, 1e-8)
        // Exactly coincident copies are counted.
        val exact = MeshTopologyAnalysis.analyze(TriangleMesh(Solids.cubeV + Solids.cubeV, Solids.cubeF))
        assertEquals(8, exact.coincidentVertexCount)
    }

    @Test fun largeProjectedCoordinates() {
        val r = MeshTopologyAnalysis.analyze(Solids.cube(10.0, 500_000.0, 4_500_000.0, 300.0))
        assertTrue(r.supportsInsideOutside); assertEquals(1000.0, r.signedVolume!!, 1e-6)
    }
}

class PseudoNormalSignedDistanceTest {
    @Test fun cubeFacesEdgesAndVertices() {
        val sd = PseudoNormalSignedDistance(MeshSpatialIndex(Solids.cube(), 4))
        assertTrue(sd.isSupported)
        val outside = sd.distance(MeshPoint(0.5, 0.4, 1.2), 5.0)!!
        assertEquals(ClosestFeature.FACE, outside.feature); assertEquals(0.2, outside.signedDistance!!, 1e-12)
        assertEquals(-0.1, sd.distance(MeshPoint(0.5, 0.4, 0.9), 5.0)!!.signedDistance!!, 1e-12)
        val edge = sd.distance(MeshPoint(1.2, 0.5, 1.2), 5.0)!!
        assertEquals(ClosestFeature.EDGE, edge.feature); assertEquals(kotlin.math.sqrt(0.08), edge.signedDistance!!, 1e-12)
        val vertex = sd.distance(MeshPoint(1.3, 1.3, 1.3), 5.0)!!
        assertEquals(ClosestFeature.VERTEX, vertex.feature); assertTrue(vertex.signedDistance!! > 0)
        val on = sd.distance(MeshPoint(0.5, 0.5, 1.0), 5.0)!!
        assertEquals(SignUnavailableReason.ON_SURFACE, on.unavailable)
    }

    @Test fun concaveSolidAgreesWithAnalyticInsideTest() {
        val sd = PseudoNormalSignedDistance(MeshSpatialIndex(Solids.lPrism(), 4))
        assertTrue(sd.report.supportsInsideOutside); assertEquals(3.0, sd.report.signedVolume!!, 1e-12)
        val r = Random(12)
        var edgesOrVertices = 0
        repeat(3000) {
            val p = MeshPoint(r.nextDouble(-0.5, 2.5), r.nextDouble(-0.5, 2.5), r.nextDouble(-0.5, 1.5))
            val d = sd.distance(p, 10.0)!!
            if (d.distance < 1e-9) return@repeat
            assertEquals("at $p (${d.feature})", Solids.insideL(p), d.signedDistance!! < 0)
            if (d.feature != ClosestFeature.FACE) edgesOrVertices++
        }
        assertTrue("edges and vertices exercised: $edgesOrVertices", edgesOrVertices > 300)
    }

    @Test fun unsupportedTopologyGivesNoSign() {
        val open = PseudoNormalSignedDistance(MeshSpatialIndex(TriangleMesh(Solids.cubeV, Solids.cubeF.copyOfRange(0, 30)), 4))
        assertFalse(open.isSupported)
        val d = open.distance(MeshPoint(0.5, 0.5, 0.5), 5.0)!!
        assertEquals(0.5, d.distance, 1e-12); assertNull(d.signedDistance); assertEquals(SignUnavailableReason.UNSUPPORTED_TOPOLOGY, d.unavailable)
        val reversed = Solids.cubeF.copyOf().also { it[7] = 6; it[8] = 5 }
        assertNull(PseudoNormalSignedDistance(MeshSpatialIndex(TriangleMesh(Solids.cubeV, reversed), 4)).distance(MeshPoint(0.5, 0.5, 2.0), 5.0)!!.signedDistance)
    }
}
