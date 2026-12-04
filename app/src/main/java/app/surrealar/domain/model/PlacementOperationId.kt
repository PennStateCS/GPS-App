package app.surrealar.domain.model

import java.util.UUID

/** New operations are structurally bound to a database generation. Bare UUIDs are
 * readable legacy evidence only; they cannot authorize new placement transactions. */
internal object PlacementOperationId {
    private fun canonicalUuid(value:String):Boolean =
        runCatching { UUID.fromString(value).toString()==value }.getOrDefault(false)
    fun create(generation:String):String {
        require(canonicalUuid(generation))
        return generation+"_"+UUID.randomUUID().toString()
    }
    fun generationOf(operation:String):String? {
        val parts=operation.split('_')
        return if(parts.size==2 && parts.all(::canonicalUuid)) parts[0] else null
    }
    fun isReadable(operation:String):Boolean =
        canonicalUuid(operation) || generationOf(operation)!=null
    fun requireBound(operation:String,generation:String) {
        require(canonicalUuid(generation) && generationOf(operation)==generation) {
            "Placement operation does not belong to this database generation"
        }
    }
}
