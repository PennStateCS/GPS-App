package io.github.pennstatecs.geokit.models.mesh

import io.github.pennstatecs.geokit.models.spatial.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MeshGeometryTest {
    private fun p(x:Double,y:Double,z:Double)=MeshPoint(x,y,z)
    private fun tetra(offset:Double=0.0)=TriangleMesh(doubleArrayOf(offset,offset,offset,offset+1,offset,offset,
        offset,offset+1,offset,offset,offset,offset+1),intArrayOf(0,2,1,0,1,3,0,3,2,1,2,3))
    @Test fun triangleGeometry(){
        val t=MeshTriangle(p(0.0,0.0,0.0),p(2.0,0.0,0.0),p(0.0,2.0,0.0))
        assertEquals(2.0,t.area(),0.0)
        assertEquals(p(0.0,0.0,1.0),t.normal())
        assertEquals(p(.5,.5,0.0),t.closestPoint(p(.5,.5,3.0)))
        assertEquals(0.0,(p(1.0,1.0,0.0)-t.closestPoint(p(2.0,2.0,1.0))).norm(),1e-14)
        assertEquals(.5,t.barycentric(p(.5,.5,4.0))!!.a,1e-14)
    }
    @Test fun closedTetrahedron(){
        for(offset in listOf(0.0,6e6)){
            val m=tetra(offset)
            assertEquals((3+sqrt(3.0))/2,MeshMeasurements.surfaceArea(m),1e-13)
            assertEquals(1.0/6,MeshMeasurements.signedShellVolume(m)!!,1e-13)
            assertTrue(MeshMeasurements.topology(m,0.0).closedOrientedEdges)
            assertEquals(p(1.0,1.0,1.0),m.bounds()!!.size())
        }
    }
    @Test fun openAndDegenerate(){
        val m=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),intArrayOf(0,1,2,0,0,1))
        val q=MeshMeasurements.topology(m,0.0)
        assertEquals(3,q.boundaryEdges);assertEquals(1,q.degenerateTriangles)
        assertNull(MeshMeasurements.signedShellVolume(m))
        assertEquals(p(.5,0.0,0.0),m.triangle(1).closestPoint(p(.5,1.0,0.0)))
    }
    @Test fun rayAndNearest(){
        val m=tetra()
        val ray=MeshRay(p(.2,.2,2.0),p(0.0,0.0,-2.0))
        assertEquals(1.0,MeshQueries.boxEntry(ray,m.bounds()!!,Double.POSITIVE_INFINITY)!!,1e-14)
        val hit=MeshQueries.firstHit(m,ray,Double.POSITIVE_INFINITY)!!
        assertEquals(1.4,hit.hit.distance,1e-14)
        assertEquals(3,hit.triangleIndex)
        assertNull(MeshQueries.firstHit(m,ray,1.0))
        assertEquals(1.0,MeshQueries.nearestPoint(m,p(-1.0,0.0,0.0),Double.POSITIVE_INFINITY)!!.distance,1e-14)
        assertNull(MeshQueries.boxEntry(MeshRay(p(2.0,0.0,0.0),p(0.0,1.0,0.0)),m.bounds()!!,Double.POSITIVE_INFINITY))
    }
    @Test fun defensiveOwnership(){
        val v=doubleArrayOf(1.0,2.0,3.0);val m=TriangleMesh(v,intArrayOf())
        v[0]=9.0;m.vertices()[0]=8.0
        assertEquals(p(1.0,2.0,3.0),m.vertex(0))
        assertNull(MeshMeasurements.surfaceCentroid(m))
        assertTrue(runCatching{TriangleMesh(v,intArrayOf(0,1,0))}.isFailure)
    }
}
