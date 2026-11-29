package io.github.pennstatecs.geokit.ar.model

import org.junit.Assert.*
import org.junit.Test

class ModelCameraPlaneTest {
    @Test fun cameraAspectAndOrbit(){
        assertEquals(16.0/9,ModelCamera.aspectRatio(1920,1080),0.0)
        assertEquals(9.0/16,ModelCamera.aspectRatio(1080,1920),0.0)
        val eye=ModelCamera.orbitEye(Vec3(1f,2f,3f),5f,0.0,90.0)
        assertEquals(6f,eye.x,1e-6f);assertEquals(2f,eye.y,1e-6f);assertEquals(3f,eye.z,1e-6f)
        assertTrue(ModelCamera.fitDistance(1.0,35.0,.5,1.0)>ModelCamera.fitDistance(1.0,35.0,1.0,1.0))
    }
    @Test fun planeDistance(){
        val p=floatArrayOf(-1f,-1f,1f,-1f,1f,1f,-1f,1f)
        val pose=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        assertEquals(3f,PlaneGeometry.closestDistance(p,4,pose,0f,3f,0f),0f)
        assertEquals(5f,PlaneGeometry.closestDistance(p,4,pose,5f,3f,0f),0f)
    }
}
