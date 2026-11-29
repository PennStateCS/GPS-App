package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.Utm
import io.github.pennstatecs.geokit.projection.SpcsZones
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class ExplicitGlbPreparationTest {
    private fun verify(kind:ModelCoordinateKind,frame:String,axes:String,points:List<MeshPoint>,
        origin:ModelEnuOrigin,expected:List<MeshPoint>,zone:Int?=null,hemi:Char?=null,epsg:Int?=null){
        val mesh=TriangleMesh(points.flatMap{listOf(it.x,it.y,it.z)}.toDoubleArray(),intArrayOf(0,1,2))
        val bytes=GlbMeshWriter.write(mesh,1.0,100000)
        val snapshot=bytes.copyOf()
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val reference=ModelCoordinateReference(kind,frame,2026.0,1.0,1.0,
            ModelHeightReference.ELLIPSOIDAL,null,zone,hemi,epsg)
        val metadata=ModelGeoreferenceMetadata(reference,origin,null,null,axes,"WEST_UP_NORTH",hash)
        val result=ExplicitGlbPreparation.prepare(bytes,metadata,null,1000.0,.001)
        assertArrayEquals(snapshot,bytes)
        val out=GlbMeshReader.read(result,100,100)
        assertEquals(3,out.vertexCount);assertArrayEquals(mesh.indices(),out.indices())
        for(i in expected.indices)assertTrue((out.vertex(i)-expected[i]).norm()<.8)
        val file=GlbTestFixtures.tempGlb(result)
        try{
            val prepared=PreparedReferenceReader.read(file)!!
            assertEquals(hash,prepared.sourceSha256);assertEquals(frame,prepared.metadata.origin.frameId)
            assertTrue(ExplicitGlbPreparation.placementCompatible(metadata,frame,2026.0))
            assertFalse(ExplicitGlbPreparation.placementCompatible(metadata,frame,null))
            assertFalse(ExplicitGlbPreparation.placementCompatible(metadata,frame,2025.0))
            assertTrue(runCatching{ExplicitGlbPreparation.prepare(result,metadata,null,1000.0,.001)}.isFailure)
        }finally{file.delete()}
    }
    private val lats=listOf(41.0,41.0,41.0001)
    private val lons=listOf(-75.0,-74.9999,-75.0)
    private fun expected(ellipsoid:Ellipsoid):List<MeshPoint>{
        val enu=LocalEnu(41.0,-75.0,100.0,ellipsoid)
        return lats.indices.map{i->val v=enu.toEnu(lats[i],lons[i],100.0);MeshPoint(-v[0],v[2],v[1])}
    }
    @Test fun geographic(){
        verify(ModelCoordinateKind.GEOGRAPHIC,"wgs84","LONGITUDE_LATITUDE_HEIGHT",
            lats.indices.map{MeshPoint(lons[it],lats[it],100.0)},ModelEnuOrigin(41.0,-75.0,100.0,"wgs84",2026.0),expected(Ellipsoid.WGS84))
    }
    @Test fun utm(){
        val projection=Utm.projection(18,'N')
        verify(ModelCoordinateKind.UTM,"wgs84","EAST_NORTH_HEIGHT",
            lats.indices.map{val v=projection.forward(lats[it],lons[it]);MeshPoint(v.first,v.second,100.0)},
            ModelEnuOrigin(41.0,-75.0,100.0,"wgs84",2026.0),expected(Ellipsoid.WGS84),18,'N')
    }
    @Test fun statePlane(){
        val projection=requireNotNull(SpcsZones.byEpsg(32128)).projection
        verify(ModelCoordinateKind.STATE_PLANE_83,"nad83-2011","EAST_NORTH_HEIGHT",
            lats.indices.map{val v=projection.forward(lats[it],lons[it]);MeshPoint(v.first,v.second,100.0)},
            ModelEnuOrigin(41.0,-75.0,100.0,"nad83-2011",2026.0),expected(Ellipsoid.GRS80),epsg=32128)
    }
    @Test fun ecef(){
        verify(ModelCoordinateKind.ECEF,"wgs84","ECEF_XYZ",
            lats.indices.map{val v=Ellipsoid.WGS84.toEcef(lats[it],lons[it],100.0);MeshPoint(v.xM,v.yM,v.zM)},
            ModelEnuOrigin(41.0,-75.0,100.0,"wgs84",2026.0),expected(Ellipsoid.WGS84))
    }
}
