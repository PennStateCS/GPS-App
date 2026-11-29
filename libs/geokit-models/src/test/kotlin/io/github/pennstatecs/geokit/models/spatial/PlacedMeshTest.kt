package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test

class PlacedMeshTest {
    @Test fun scaledAndTranslatedRay(){
        val mesh=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),intArrayOf(0,1,2))
        val p=PlacedMesh(MeshSpatialIndex(mesh,1),floatArrayOf(2f,0f,0f,0f,0f,3f,0f,0f,0f,0f,4f,0f,10f,20f,30f,1f))
        val ray=MeshRay(MeshPoint(10.5,20.5,40.0),MeshPoint(0.0,0.0,-1.0))
        val hit=p.firstHit(ray,20.0)!!
        assertEquals(10.0,hit.distance,1e-12)
        assertEquals(30.0,hit.point.z,1e-12)
        assertNull(p.firstHit(ray,9.0))
    }
}
