package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class ModelDeclarationReaderTest {
    private fun metadata(hash:String?):ModelGeoreferenceMetadata {
        val r=ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC,"wgs84",null,1.0,1.0,
            ModelHeightReference.ELLIPSOIDAL,null,null,null,null)
        return ModelGeoreferenceMetadata(r,ModelEnuOrigin(41.0,-76.0,300.0,"wgs84",null),
            null,null,"LONGITUDE_HEIGHT_NEGATIVE_LATITUDE","WEST_UP_NORTH",hash)
    }
    @Test fun embeddedDeclarationAndConflict(){
        val raw=GoldenGlbs.triangle();val glb=GlbContainer.parse(raw)!!
        val j=JSONObject(glb.text(glb.json!!))
        val extras=JSONObject().put(ModelDeclarationReader.EMBEDDED_KEY,JSONObject(ModelGeoreferenceCodec.encode(metadata(null))))
        j.put("asset",JSONObject().put("version","2.0").put("extras",extras))
        val f=GlbTestFixtures.tempGlb(glb.rewriteJson(j.toString().toByteArray(Charsets.UTF_8)))
        assertTrue(ModelDeclarationReader.read(f,null) is ModelDeclaration.Declared)
        extras.put(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY,GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE)
        f.writeBytes(glb.rewriteJson(j.toString().toByteArray(Charsets.UTF_8)))
        assertTrue(ModelDeclarationReader.read(f,null) is ModelDeclaration.Rejected)
    }
    @Test fun sidecarFingerprint(){
        val raw=GoldenGlbs.triangle();val f=GlbTestFixtures.tempGlb(raw)
        val hash=MessageDigest.getInstance("SHA-256").digest(raw).joinToString(""){"%02x".format(it)}
        val sidecar=File.createTempFile("georeference-", ".json")
        try{
            assertSame(ModelDeclaration.Absent,ModelDeclarationReader.read(f,null))
            sidecar.writeText(ModelGeoreferenceCodec.encode(metadata(hash)))
            assertTrue(ModelDeclarationReader.read(f,sidecar) is ModelDeclaration.Declared)
            sidecar.writeText(ModelGeoreferenceCodec.encode(metadata("0".repeat(64))))
            assertTrue(ModelDeclarationReader.read(f,sidecar) is ModelDeclaration.Rejected)
        }finally{sidecar.delete();f.delete()}
    }
}
