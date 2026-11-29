package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import org.junit.Assert.*
import org.junit.Test

class EarthworkTest {
    private fun slope()=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,10.0,0.0,10.0,0.0,10.0,0.0),intArrayOf(0,1,2))
    @Test fun exactCutFillOnSlopingTriangle(){
        val r=Earthwork.againstElevation(slope(),5.0)
        assertEquals(12.5,r.cutAreaM2,1e-12)
        assertEquals(37.5,r.fillAreaM2,1e-12)
        assertEquals(125.0/6,r.cutM3,1e-12)
        assertEquals(625.0/6,r.fillM3,1e-12)
        assertEquals(-250.0/3,r.netM3,1e-12)
        assertEquals(50.0,r.projectedAreaM2,1e-12)
    }
    @Test fun levelAndEntirelyAbove(){
        val mesh=TriangleMesh(doubleArrayOf(0.0,0.0,5.0,2.0,0.0,5.0,0.0,2.0,5.0),intArrayOf(0,1,2))
        val a=Earthwork.againstElevation(mesh,5.0)
        assertEquals(2.0,a.levelAreaM2,0.0);assertEquals(0.0,a.cutM3,0.0)
        assertEquals(6.0,Earthwork.againstElevation(mesh,2.0).cutM3,1e-12)
        assertEquals(6.0,Earthwork.againstElevation(mesh,8.0).fillM3,1e-12)
    }
    @Test fun stitchingClosedLoopAndDuplicate(){
        val p=listOf(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,0.0,0.0),MeshPoint(1.0,1.0,0.0),MeshPoint(0.0,1.0,0.0))
        val segments=(0..3).map{SectionSegment(it,p[it],p[(it+1)%4])}+SectionSegment(4,p[1],p[0])
        val r=SectionStitching.stitch(MeshSection(segments,0,0),0.0,10)
        assertEquals(1,r.duplicateSegments);assertTrue(r.paths.single().closed)
        assertEquals(4.0,r.paths.single().length,1e-12)
    }
    @Test fun stitchingNearEndpointsAndBranch(){
        val a=MeshPoint(0.0,0.0,0.0);val b=MeshPoint(1.0,0.0,0.0)
        val c=MeshPoint(2.0,0.0,0.0);val d=MeshPoint(1.0,1.0,0.0)
        val s=MeshSection(listOf(SectionSegment(0,a,b),SectionSegment(1,MeshPoint(1.000001,0.0,0.0),c),SectionSegment(2,b,d)),0,0)
        val r=SectionStitching.stitch(s,0.00001,6)
        assertEquals(1,r.branchVertices);assertEquals(3,r.paths.size)
    }
}
