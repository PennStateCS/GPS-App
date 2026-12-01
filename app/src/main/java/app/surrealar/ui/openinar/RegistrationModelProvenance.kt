package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.georef.ModelDeclaration
import io.github.pennstatecs.geokit.models.georef.ModelDeclarationReader
import io.github.pennstatecs.geokit.models.georef.PreparedReferenceReader
import java.io.File
import java.io.IOException

/** Registration is anchor-relative, not authoritative georeferenced placement.
 * Do not invent provenance for an undeclared/legacy model; reject an explicitly
 * incompatible or unprepared declaration instead of absorbing it into the fit.
 * Read on a worker, never in the rendering loop.
 */
internal object RegistrationModelProvenance {
    fun inspect(file:File,anchorFrame:String,anchorEpoch:Double):String {
        if(!file.extension.equals("glb",ignoreCase=true))
            return "Model reference provenance not established; anchor-relative registration only"
        val prepared=try { PreparedReferenceReader.read(file) }
            catch(e:IOException) { throw IllegalArgumentException("Cannot read model reference provenance",e) }
        if(prepared!=null) {
            require(prepared.placementCompatible(anchorFrame,anchorEpoch)) {
                "Prepared model frame, epoch or output axes are incompatible with the anchor; common-reference preparation required"
            }
            require(prepared.matchesCurrentRegistry()) { "Prepared model transformation provenance no longer matches the registry" }
            return "Prepared model frame and epoch compatible; registration remains anchor-relative, not verified georeferenced placement"
        }
        return when(ModelDeclarationReader.read(file,null)) {
            ModelDeclaration.Absent -> "Model reference provenance not established; anchor-relative registration only"
            is ModelDeclaration.Declared -> throw IllegalArgumentException("Declared model has not been explicitly prepared for registration")
            is ModelDeclaration.Rejected -> throw IllegalArgumentException("Invalid or conflicting model reference declaration")
        }
    }
}
