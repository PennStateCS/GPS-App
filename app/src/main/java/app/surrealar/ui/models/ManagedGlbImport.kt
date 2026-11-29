package app.surrealar.ui.models

import app.surrealar.domain.model.EmbeddedModelLocation
import app.surrealar.domain.model.ModelLocationConfidence
import io.github.pennstatecs.geokit.models.georef.GlbGeoreferenceReprojector
import io.github.pennstatecs.geokit.models.georef.ModelPreparation
import io.github.pennstatecs.geokit.models.georef.PreparedModelOrigin
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/** Database references the render file; bundle deletion retains or removes
 * original and derivative together. No CRS is inferred from adjacent files. */
internal object ManagedGlbImport {
    data class Outcome(val renderFile:File,val location:EmbeddedModelLocation?)
    fun prepare(source:File,maxRenderBytes:Long):Outcome {
        // Explicit declarations are retained, but not converted or assigned an
        // app WGS84 location until frame/epoch and render-axis support is available.
        when(val declaration=io.github.pennstatecs.geokit.models.georef.ModelDeclarationReader.read(source,null)){
            is io.github.pennstatecs.geokit.models.georef.ModelDeclaration.Declared -> {
                val metadata=declaration.metadata
                val dir=requireNotNull(source.parentFile)
                val sidecar=File(dir,"georeference.json")
                check(!sidecar.exists())
                writeAtomically(sidecar,io.github.pennstatecs.geokit.models.georef.ModelGeoreferenceCodec.encode(metadata))
                return Outcome(source,null)
            }
            is io.github.pennstatecs.geokit.models.georef.ModelDeclaration.Rejected -> {
                app.surrealar.util.DiagnosticsLogger.w("MODEL","Explicit model reference inspection failed; automatic reprojection skipped")
                return Outcome(source,null)
            }
            io.github.pennstatecs.geokit.models.georef.ModelDeclaration.Absent -> Unit
        }
        val recovered=PreparedModelOrigin.read(source)
        if(recovered!=null)return Outcome(source,EmbeddedModelLocation(
            latitude=recovered.latitudeDeg,longitude=recovered.longitudeDeg,
            altitudeMeters=recovered.heightM,confidence=ModelLocationConfidence.LOW,
            source="legacy-prepared-origin-assumed"))
        if(!GlbGeoreferenceReprojector.isCandidate(source.name,source.length()))return Outcome(source,null)
        val dir=requireNotNull(source.parentFile)
        var prepared=File(dir,"prepared.glb")
        var i=1
        while(prepared.exists()||prepared.canonicalFile==source.canonicalFile)prepared=File(dir,"prepared_${i++}.glb")
        val result=ModelPreparation.reprojectLegacy(source,prepared)
        if(result !is GlbGeoreferenceReprojector.Result.Reprojected)return Outcome(source,null)
        var manifestFile:File?=null
        try {
            require(prepared.length()<=maxRenderBytes)
            val manifest=JSONObject().put("version",1).put("source",source.name)
                .put("prepared",prepared.name).put("sourceSha256",sha256(source))
                .put("preparedSha256",sha256(prepared)).put("method",result.method)
                .put("referenceAssumed",true).put("marker",GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE)
            var file=File(dir,"preparation.json")
            var n=1
            while(file.exists())file=File(dir,"preparation_${n++}.json")
            manifestFile=file
            writeAtomically(file,manifest.toString())
            return Outcome(prepared,EmbeddedModelLocation(latitude=result.origin.latitudeDeg,
                longitude=result.origin.longitudeDeg,altitudeMeters=result.origin.heightM,
                confidence=ModelLocationConfidence.LOW,source=result.method))
        }catch(e:Exception){prepared.delete();manifestFile?.delete();throw e}
    }
    /** Provenance is never published partially: write a fsynced temp file in the same directory, then rename. An
     * interruption leaves either no file or the complete one (the temp file is removed on failure). */
    internal fun writeAtomically(target:File,text:String){
        check(!target.exists()){"Refusing to overwrite ${target.name}"}
        val dir=requireNotNull(target.absoluteFile.parentFile)
        val temp=File.createTempFile(".${target.name}.",".tmp",dir)
        try {
            java.io.FileOutputStream(temp).use{it.write(text.toByteArray(Charsets.UTF_8));it.fd.sync()}
            if(target.exists()||!temp.renameTo(target))throw java.io.IOException("Could not publish ${target.name}")
        }finally{temp.delete()}
    }

    private fun sha256(file:File):String {
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input->
            val buffer=ByteArray(65536)
            while(true){val n=input.read(buffer);if(n<0)break;if(n>0)digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
}
