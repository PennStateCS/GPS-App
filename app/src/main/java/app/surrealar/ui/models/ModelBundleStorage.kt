package app.surrealar.ui.models

import app.surrealar.data.files.ModelFileCleaner
import java.io.File

/**
 * Storage of one imported model, kept apart because they differ for a prepared georeferenced GLB: the bundle
 * holds the retained original source, the separate prepared (rendered) file and its provenance, so it occupies
 * roughly twice the source size. [renderBytes] is what the renderer loads (and what the import size limit and the
 * model row's size describe); [bundleBytes] is everything deleting the model frees.
 */
internal data class ModelStorage(
    val renderBytes: Long,
    val sourceBytes: Long,
    /** Null when the source itself is rendered (no prepared copy). */
    val preparedBytes: Long?,
    val bundleBytes: Long,
) {
    fun logFields(): String =
        "renderBytes=$renderBytes sourceBytes=$sourceBytes preparedBytes=${preparedBytes ?: "none"} bundleBytes=$bundleBytes"
}

internal object ModelBundleStorage {
    fun measure(source: File, render: File, modelsRoot: File): ModelStorage {
        val owner = runCatching { ModelFileCleaner.deletionTarget(render, modelsRoot) }.getOrNull()
        val bundleBytes = if (owner != null && owner.isDirectory) owner.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            else render.length()
        val prepared = if (render.canonicalFile != source.canonicalFile) render.length() else null
        return ModelStorage(render.length(), source.length(), prepared, bundleBytes)
    }
}
