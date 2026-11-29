package io.github.pennstatecs.geokit.ar.model

import org.junit.Assert.*
import org.junit.Test

class ResolvedModelTransformTest {
    @Test fun placementAndInverse(){
        val b=ModelBounds.fromMinMax(-1f,-2f,-3f,3f,4f,5f)
        val p=ModelPlacement(scale=2f,yawDeg=25f,pitchDeg=12f,rollDeg=-7f,moveEastM=3f,moveUpM=2f,moveNorthM=4f)
        val r=ResolvedModelTransform(b,p,1.5f)
        assertEquals(3f,r.effectiveScale,0f)
        val q=Vec3(1f,2f,3f);val v=r.toLocal(r.toAnchor(q))
        assertEquals(q.x,v.x,1e-5f);assertEquals(q.y,v.y,1e-5f);assertEquals(q.z,v.z,1e-5f)
        assertEquals(1.0,PlacementResolution.scale(Double.NaN,2.0),0.0)
        assertEquals(2.0,PlacementResolution.finite(Double.NaN,2.0),0.0)
    }
    @Test fun affineBounds(){
        val matrix=floatArrayOf(0f,1f,0f,0f,-1f,0f,0f,0f,0f,0f,1f,0f,10f,20f,30f,1f)
        assertArrayEquals(floatArrayOf(8f,19f,27f,12f,21f,33f),
            TransformedBounds.worldAabb(floatArrayOf(0f,0f,0f),floatArrayOf(1f,2f,3f),matrix),0f)
    }
}
