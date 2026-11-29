package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import org.json.JSONObject

class PreparedModelOriginTest {
    @Test fun recoverAssumedOriginAndDoNotRewrite(){
        val file=File.createTempFile("prepared-", ".glb")
        try {
            val mesh=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),intArrayOf(0,1,2))
            val glb=GlbContainer.parse(GlbMeshWriter.write(mesh,0.0,10000))!!
            val root=JSONObject(glb.text(glb.json!!))
            root.getJSONObject("asset").put("extras",JSONObject()
                .put(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY,GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE)
                .put("surrealarReprojectionOrigin",JSONObject().put("latitudeDeg",41.0).put("longitudeDeg",-75.0)
                    .put("assumedEllipsoidalHeightM",100.0).put("referenceAssumed",true).put("outputAxes","WEST_UP_NORTH")))
            val bytes=glb.rewriteJson(root.toString().toByteArray(Charsets.UTF_8));file.writeBytes(bytes)
            val o=PreparedModelOrigin.read(file)!!
            assertEquals(41.0,o.latitudeDeg,0.0)
            assertEquals(-75.0,o.longitudeDeg,0.0)
            assertTrue(ModelPreparation.replaceLegacyImport(file) is GlbGeoreferenceReprojector.Result.NotGeoreferenced)
            assertArrayEquals(bytes,file.readBytes())
            root.getJSONObject("asset").getJSONObject("extras").remove("surrealarReprojectionOrigin")
            file.writeBytes(glb.rewriteJson(root.toString().toByteArray(Charsets.UTF_8)))
            assertNull(PreparedModelOrigin.read(file))
        }finally{file.delete()}
    }
}
