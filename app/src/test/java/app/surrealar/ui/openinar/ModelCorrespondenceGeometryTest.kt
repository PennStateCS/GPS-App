package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.MeshRay
import org.junit.Assert.*
import org.junit.Test

class ModelCorrespondenceGeometryTest {
    private val geometry=ModelCorrespondenceGeometry(TriangleMesh(doubleArrayOf(0.0,0.0,0.0,2.0,0.0,0.0,0.0,2.0,0.0),intArrayOf(0,1,2)))
    private val matrix=floatArrayOf(2f,0f,0f,0f,0f,3f,0f,0f,0f,0f,1f,0f,10f,20f,30f,1f)
    private fun ray(x:Double,y:Double)=MeshRay(MeshPoint(x,y,35.0),MeshPoint(0.0,0.0,-1.0))
    @Test fun returnsLocalAndWorldCoordinates(){
        val h=geometry.select(matrix,ray(11.0,21.5),ModelCorrespondenceGeometry.Snap.SURFACE,0.0)!!
        assertEquals(.5,h.local.x,1e-9);assertEquals(.5,h.local.y,1e-9)
        assertEquals(30.0,h.world.z,1e-9);assertEquals(5.0,h.rayDistanceM,1e-9)
    }
    @Test fun vertexSnapUsesWorldDistanceAndLimit(){
        val h=geometry.select(matrix,ray(10.1,20.1),ModelCorrespondenceGeometry.Snap.VERTEX,.25)!!
        assertEquals(0.0,h.local.x,1e-9);assertEquals(0.0,h.local.y,1e-9)
        assertNull(geometry.select(matrix,ray(11.0,21.5),ModelCorrespondenceGeometry.Snap.VERTEX,.25))
    }
    @Test fun edgeAndMidpointSnap(){
        val h=geometry.select(matrix,ray(12.0,20.1),ModelCorrespondenceGeometry.Snap.EDGE,.25)!!
        assertEquals(1.0,h.local.x,1e-9);assertEquals(0.0,h.local.y,1e-9)
        val m=geometry.select(matrix,ray(12.0,20.1),ModelCorrespondenceGeometry.Snap.EDGE_MIDPOINT,.25)!!
        assertEquals(1.0,m.local.x,1e-9);assertEquals(0.0,m.local.y,1e-9)
        assertNull(geometry.select(matrix,ray(50.0,50.0),ModelCorrespondenceGeometry.Snap.SURFACE,0.0))
    }
}
