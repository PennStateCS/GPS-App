package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.gltf.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class MeshGenerationTest {
    private fun p(x:Double,y:Double,z:Double)=MeshPoint(x,y,z)
    @Test fun boxAndRoundTrip(){
        val m=MeshGeneration.box(MeshBox(p(0.0,0.0,0.0),p(2.0,3.0,4.0)))
        assertEquals(24.0,MeshMeasurements.signedShellVolume(m)!!,1e-12)
        assertEquals(52.0,MeshMeasurements.surfaceArea(m),1e-12)
        val b=GlbMeshWriter.write(m,0.0,10000)
        val r=GlbMeshReader.read(b,100,100)
        assertArrayEquals(m.vertices(),r.vertices(),0.0)
        assertArrayEquals(m.indices(),r.indices())
    }
    @Test fun cylinderVolumeAndOpenEnds(){
        val n=32;val a=p(0.0,0.0,0.0);val b=p(3.0,4.0,0.0)
        val m=MeshGeneration.cylinder(a,b,2.0,n,true)
        assertEquals(0.5*n*4*sin(2*PI/n)*5,MeshMeasurements.signedShellVolume(m)!!,1e-10)
        val open=MeshGeneration.cylinder(a,b,2.0,n,false)
        assertEquals(2*n,MeshMeasurements.topology(open,0.0).boundaryEdges)
    }
    @Test fun convexExtrusionAndRoute(){
        val ring=listOf(p(0.0,0.0,2.0),p(3.0,0.0,2.0),p(3.0,2.0,2.0),p(0.0,2.0,2.0))
        val m=MeshGeneration.extrudeConvex(ring.reversed(),4.0)
        assertEquals(24.0,MeshMeasurements.signedShellVolume(m)!!,1e-12)
        assertTrue(runCatching{MeshGeneration.extrudeConvex(listOf(ring[0],ring[2],ring[1],ring[3]),1.0)}.isFailure)
        val route=MeshGeneration.pipeRoute(ring.take(3),.1,8,true,100,100)
        assertEquals(64,route.triangleCount)
        assertTrue(runCatching{MeshGeneration.pipeRoute(ring.take(3),.1,8,true,1,100)}.isFailure)
    }
    @Test fun floatPrecisionAndOutputBudget(){
        val m=MeshGeneration.box(MeshBox(p(6000000.0,0.0,0.0),p(6000000.1,1.0,1.0)))
        assertTrue(runCatching{GlbMeshWriter.write(m,.01,10000)}.isFailure)
        assertTrue(runCatching{GlbMeshWriter.write(m,1.0,10000)}.isFailure)
        val rebased=MeshFrames.rebase(p(6000000.0,0.0,0.0)).transform(m)
        assertTrue(GlbMeshWriter.write(rebased,.000001,10000).isNotEmpty())
        assertTrue(runCatching{GlbMeshWriter.write(rebased,.000001,20)}.isFailure)
    }
}
