package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import org.junit.Assert.*
import org.junit.Test

class TerrainSectionsTest {
    private fun p(x:Double,y:Double,z:Double)=MeshPoint(x,y,z)
    private fun slope()=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,10.0,0.0,10.0,0.0,10.0,0.0),intArrayOf(0,1,2))
    @Test fun frameConversionsAndRebase(){
        val source=p(1000.0,2000.0,3000.0)
        val t=MeshFrames.westUpNorthToEnu(source,0.3048)
        val q=t.forward(p(1010.0,2020.0,3030.0))
        assertEquals(-3.048,q.x,1e-12);assertEquals(9.144,q.y,1e-12);assertEquals(6.096,q.z,1e-12)
        assertEquals(0.0,(t.inverse(q)-p(1010.0,2020.0,3030.0)).norm(),1e-12)
        assertEquals(p(0.0,0.0,0.0),MeshFrames.rebase(source).forward(source))
        val eus=MeshFrames.eastUpSouthToEnu(p(0.0,0.0,0.0),1.0)
        assertEquals(p(1.0,-3.0,2.0),eus.forward(p(1.0,2.0,3.0)))
        assertFalse(t.reflected)
    }
    @Test fun reflectionPreservesOrientedNormal(){
        val m=slope()
        val t=MeshFrameTransform(p(0.0,0.0,0.0),p(0.0,0.0,0.0),1.0,
            doubleArrayOf(-1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0))
        assertTrue(t.reflected)
        assertArrayEquals(intArrayOf(0,2,1),t.transform(m).indices())
        assertEquals(MeshMeasurements.surfaceArea(m),MeshMeasurements.surfaceArea(t.transform(m)),1e-12)
    }
    @Test fun exactContourAndCoplanar(){
        val c=TerrainSections.contour(slope(),4.0,0.0,10)
        val seg=c.section.segments.single()
        assertEquals(4.0,seg.start.x,1e-12);assertEquals(4.0,seg.end.x,1e-12)
        assertEquals(6.0,seg.length,1e-12)
        val flat=TriangleMesh(doubleArrayOf(0.0,0.0,1.0,1.0,0.0,1.0,0.0,1.0,1.0),intArrayOf(0,1,2))
        val f=TerrainSections.contour(flat,1.0,0.0,10)
        assertEquals(1,f.section.coplanarTriangles);assertTrue(f.section.segments.isEmpty())
        assertTrue(runCatching{TerrainSections.contours(slope(),doubleArrayOf(2.0,4.0),0.0,1)}.isFailure)
    }
    @Test fun finiteCrossSection(){
        val result=TerrainSections.crossSection(slope(),2.0,2.0,6.0,2.0,0.0,10)
        val seg=result.segments.single()
        assertEquals(4.0,result.lengthM,1e-12)
        assertEquals(0.0,seg.startStationM,1e-12);assertEquals(4.0,seg.endStationM,1e-12)
        assertEquals(2.0,seg.startElevationM,1e-12);assertEquals(6.0,seg.endElevationM,1e-12)
    }
    @Test fun planeTouchAndSharedEdge(){
        val m=slope()
        val touch=TerrainSections.contour(m,10.0,0.0,10).section
        assertEquals(1,touch.pointTouches);assertTrue(touch.segments.isEmpty())
        val edge=TerrainSections.contour(m,0.0,0.0,10).section
        assertEquals(10.0,edge.segments.single().length,1e-12)
    }
}
