package io.github.pennstatecs.geokit.models.optimize

import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test

class MeshCleanupTest {
    @Test fun weldRemoveAndComponents(){
        val mesh=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0,
            -0.0,0.0,0.0,9.0,9.0,9.0,10.0,0.0,0.0,11.0,0.0,0.0,10.0,1.0,0.0),
            intArrayOf(0,1,2,1,2,3,0,3,1,5,6,7))
        val r=MeshCleanup.clean(mesh,true,0.0,true,false)
        assertEquals(1,r.weldedVertices);assertEquals(1,r.unusedVerticesRemoved)
        assertEquals(1,r.degenerateTrianglesRemoved);assertEquals(1,r.duplicateTrianglesRemoved)
        assertEquals(6,r.mesh.vertexCount);assertEquals(2,r.mesh.triangleCount)
        assertArrayEquals(intArrayOf(0,1),MeshCleanup.vertexConnectedComponents(r.mesh))
    }
    @Test fun windingPolicy(){
        val m=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),intArrayOf(0,1,2,0,2,1))
        assertEquals(2,MeshCleanup.clean(m,false,0.0,true,false).mesh.triangleCount)
        assertEquals(1,MeshCleanup.clean(m,false,0.0,true,true).mesh.triangleCount)
    }
    @Test fun precisionAndMemory(){
        val m=TriangleMesh(doubleArrayOf(6000000.0,0.0,0.0,6000000.1,0.0,0.0,6000000.0,1.0,0.0),intArrayOf(0,1,2))
        val r=MeshDiagnostics.floatPrecision(m,.01)
        assertEquals(.1,r.maximumError!!,1e-8);assertEquals(1,r.verticesOverTolerance);assertEquals(1,r.collapsedTriangles)
        assertEquals(84L,MeshDiagnostics.memory(m).packedMeshBytes)
        assertEquals(48L,MeshDiagnostics.memory(m).packedRenderBytes)
    }
}
