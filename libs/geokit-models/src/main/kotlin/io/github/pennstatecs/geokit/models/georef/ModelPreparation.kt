package io.github.pennstatecs.geokit.models.georef

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Staged preparation to a separate destination. Source remains unchanged. */
public object ModelPreparation {
    /** Caller chooses a private directory and unused destination and serializes access.
     * No overwrite; only successful reprojection produces an output file. */
    public fun reprojectLegacy(source:File,destination:File):GlbGeoreferenceReprojector.Result {
        require(source.isFile&&!destination.exists()&&source.canonicalFile!=destination.canonicalFile)
        require(GlbGeoreferenceReprojector.isCandidate(source.name,source.length()))
        val result=GlbGeoreferenceReprojector.reproject(source.readBytes())
        if(result !is GlbGeoreferenceReprojector.Result.Reprojected)return result
        val temp=File.createTempFile("geokit-prepared-", ".tmp", destination.absoluteFile.parentFile)
        try {
            FileOutputStream(temp).use{it.write(result.bytes);it.fd.sync()}
            if(destination.exists()||!temp.renameTo(destination))throw IOException("Could not publish prepared model")
            return result
        }finally{temp.delete()}
    }
}
