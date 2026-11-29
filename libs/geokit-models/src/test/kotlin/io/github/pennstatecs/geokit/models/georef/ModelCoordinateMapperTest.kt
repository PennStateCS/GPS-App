package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.projection.Utm
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import org.junit.Assert.*
import org.junit.Test

class ModelCoordinateMapperTest {
    private val frame="wgs84"
    private val origin=ModelEnuOrigin(41.0,-75.0,100.0,frame,2026.0)
    private fun ref(kind:ModelCoordinateKind,height:ModelHeightReference=ModelHeightReference.ELLIPSOIDAL,
        zone:Int?=null,hemisphere:Char?=null)=ModelCoordinateReference(kind,frame,2026.0,1.0,1.0,
        height,if(height==ModelHeightReference.ORTHOMETRIC)"test-datum" else null,zone,hemisphere,null)
    @Test fun geographicAndProjectedAgree(){
        val geo=ModelCoordinateMapper(ref(ModelCoordinateKind.GEOGRAPHIC),origin,null)
        val utm=ModelCoordinateMapper(ref(ModelCoordinateKind.UTM,zone=18,hemisphere='N'),origin,null)
        val p=Utm.forward(41.0001,-74.9999,18)
        val a=geo.toEnu(MeshPoint(-74.9999,41.0001,102.0))
        val b=utm.toEnu(MeshPoint(p.eastingM,p.northingM,102.0))
        assertEquals(0.0,(a-b).norm(),0.001)
        val q=geo.enuToGeographic(a)
        assertEquals(-74.9999,q.x,1e-10);assertEquals(41.0001,q.y,1e-10)
        assertEquals(102.0,q.z,1e-6)
    }
    @Test fun ecefAndOrthometric(){
        val e=Ellipsoid.WGS84.toEcef(41.0,-75.0,100.0)
        val mapper=ModelCoordinateMapper(ref(ModelCoordinateKind.ECEF),origin,null)
        assertEquals(0.0,mapper.toEnu(MeshPoint(e.xM,e.yM,e.zM)).norm(),1e-6)
        val orth=ModelCoordinateMapper(ref(ModelCoordinateKind.GEOGRAPHIC,ModelHeightReference.ORTHOMETRIC),origin,ModelUndulation{_,_->-30.0})
        assertEquals(0.0,orth.toEnu(MeshPoint(-75.0,41.0,130.0)).norm(),1e-6)
    }
    @Test fun missingHeightAndRadiusReject(){
        assertTrue(runCatching{ModelCoordinateMapper(ref(ModelCoordinateKind.GEOGRAPHIC,ModelHeightReference.UNKNOWN),origin,null)}.isFailure)
        val m=ModelCoordinateMapper(ref(ModelCoordinateKind.GEOGRAPHIC,ModelHeightReference.ORTHOMETRIC),origin,ModelUndulation{_,_->null})
        assertTrue(runCatching{m.toEnu(MeshPoint(-75.0,41.0,100.0))}.isFailure)
        val geo=ModelCoordinateMapper(ref(ModelCoordinateKind.GEOGRAPHIC),origin,null)
        assertTrue(runCatching{geo.reproject(TriangleMesh(doubleArrayOf(-74.0,41.0,100.0),intArrayOf()),10.0)}.isFailure)
    }
}
