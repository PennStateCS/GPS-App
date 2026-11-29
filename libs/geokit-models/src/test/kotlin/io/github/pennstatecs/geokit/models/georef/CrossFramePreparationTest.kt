package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.datum.*
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class CrossFramePreparationTest {
    @Test fun transformOriginAndRejectEpochMismatch(){
        val bytes=GlbMeshWriter.write(TriangleMesh(doubleArrayOf(-75.0,41.0,100.0,-74.9999,41.0,100.0,-75.0,41.0001,100.0),intArrayOf(0,1,2)),1.0,100000)
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        val reference=ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC,"itrf2014",2026.0,1.0,1.0,ModelHeightReference.ELLIPSOIDAL,null,null,null,null)
        val m=ModelGeoreferenceMetadata(reference,ModelEnuOrigin(41.0,-75.0,100.0,"itrf2014",2026.0),null,null,"LONGITUDE_LATITUDE_HEIGHT","WEST_UP_NORTH",hash)
        val result=ExplicitGlbPreparation.prepareInFrame(bytes,m,null,"nad83-2011",2026.0,1000.0,.001)
        val f=GlbTestFixtures.tempGlb(result)
        try{
            val p=PreparedReferenceReader.read(f)!!
            val lookup=FrameTransformationRegistry.DEFAULT.find("itrf2014","nad83-2011",CoordinateEpoch(2026.0)) as FrameTransformationLookup.Available
            val expected=lookup.apply(GeodeticPosition(41.0,-75.0,100.0))
            assertEquals(expected.latDeg,p.targetOrigin.latitudeDeg,1e-12)
            assertEquals(expected.lonDeg,p.targetOrigin.longitudeDeg,1e-12)
            assertEquals(expected.heightM,p.targetOrigin.ellipsoidalHeightM,1e-9)
            assertEquals("nad83-2011",p.targetOrigin.frameId)
            assertEquals("itrf2014",p.metadata.origin.frameId)
            assertNotNull(p.transformationDescription)
            assertTrue(runCatching{ExplicitGlbPreparation.prepareInFrame(bytes,m,null,"nad83-2011",2025.0,1000.0,.001)}.isFailure)
            assertTrue(runCatching{ExplicitGlbPreparation.prepareInFrame(bytes,m,null,"wgs84",2026.0,1000.0,.001)}.isFailure)
        }finally{f.delete()}
    }
}
