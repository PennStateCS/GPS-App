package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import io.github.pennstatecs.geokit.models.glb.GlbContainer
import org.json.JSONObject

/** Staged preparation to a separate destination. Source remains unchanged. */
public object ModelPreparation {
    /** Caller chooses a private directory and unused destination and serializes access.
     * No overwrite; only successful reprojection produces an output file. */
    public fun reprojectLegacy(source:File,destination:File):GlbGeoreferenceReprojector.Result {
        require(source.isFile&&!destination.exists()&&source.canonicalFile!=destination.canonicalFile)
        require(GlbGeoreferenceReprojector.isCandidate(source.name,source.length()))
        val result=GlbGeoreferenceReprojector.reproject(readBounded(source))
        if(result !is GlbGeoreferenceReprojector.Result.Reprojected)return result
        val temp=File.createTempFile("geokit-prepared-", ".tmp", destination.absoluteFile.parentFile)
        try {
            FileOutputStream(temp).use{it.write(result.bytes);it.fd.sync()}
            if(destination.exists()||!temp.renameTo(destination))throw IOException("Could not publish prepared model")
            return result
        }finally{temp.delete()}
    }

    /** Atomic replacement for a caller-owned local import copy. The original external asset
     * is not affected. If atomic replacement is unsupported, fail without a non-atomic fallback.
     * Caller must serialize access. No persistent source backup is created by this method. */
    public fun replaceLegacyImport(file:File):GlbGeoreferenceReprojector.Result {
        require(file.isFile&&GlbGeoreferenceReprojector.isCandidate(file.name,file.length()))
        val result=GlbGeoreferenceReprojector.reproject(readBounded(file))
        if(result !is GlbGeoreferenceReprojector.Result.Reprojected)return result
        val temp=File.createTempFile("geokit-prepared-", ".tmp",file.absoluteFile.parentFile)
        try {
            FileOutputStream(temp).use{it.write(result.bytes);it.fd.sync()}
            Files.move(temp.toPath(),file.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            return result
        }finally{temp.delete()}
    }

    private fun readBounded(file:File):ByteArray=RandomAccessFile(file,"r").use{input->
        val size=input.length()
        require(size in 1L..GlbGeoreferenceReprojector.MAX_FILE_BYTES.toLong())
        val bytes=ByteArray(size.toInt())
        input.readFully(bytes)
        require(input.length()==size){"Source size changed"}
        bytes
    }
}

/** Read only the bounded JSON chunk of a prepared GLB. These legacy coordinates are
 * assumed, not verified; older marker-only files have no recoverable origin. */
public object PreparedModelOrigin {
    public fun read(file:File):GeoreferencedOrigin? {
        if(!file.extension.equals("glb",true))return null
        return try {
            RandomAccessFile(file,"r").use{input->
                val h=GlbContainer.readHead(input)
                h.require(GlbContainer.HEAD_BYTES)
                if(h.magic!=GlbContainer.MAGIC||h.version!=GlbContainer.VERSION_2||
                    GlbContainer.unsigned(h.declaredLength)!=input.length()||
                    h.firstChunkType!=GlbContainer.CHUNK_JSON||
                    h.firstChunkLength !in 1..GlbGeoreferenceDetector.MAX_JSON_BYTES||
                    h.firstChunkLength%4!=0||
                    20L+h.firstChunkLength>input.length())return null
                val data=ByteArray(h.firstChunkLength);input.readFully(data)
                val extras=BoundedJson.parseObject(String(data,Charsets.UTF_8),GlbGeoreferenceDetector.MAX_JSON_BYTES)
                    .optJSONObject("asset")?.optJSONObject("extras")?:return null
                if(extras.optString(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY)!=GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE)return null
                val o=extras.optJSONObject("surrealarReprojectionOrigin")?:return null
                if(o.opt("referenceAssumed")!=true||o.optString("outputAxes")!="WEST_UP_NORTH")return null
                fun number(key:String):Double=(o.get(key) as Number).toDouble()
                val lat=number("latitudeDeg");val lon=number("longitudeDeg");val alt=number("assumedEllipsoidalHeightM")
                if(lat !in -90.0..90.0||lon !in -180.0..180.0||!alt.isFinite())return null
                GeoreferencedOrigin(lat,lon,alt)
            }
        }catch(e:Exception){null}
    }
}
