package app.surrealar.data.files

import app.surrealar.util.diagnostics.LogPrivacy
import app.surrealar.util.DevLog
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.DiagTags
import java.io.File

/**
 * Centralized deletion of a model's on-disk files (the imported model file and its thumbnail).
 *
 * Why this exists: model deletion is intentionally split across layers — `ModelRepository` removes
 * the Room row and the **thumbnail** file, while `ModelsViewModel` removes the **imported model**
 * file (after the row is gone). Both delegate here so the file-cleanup logic lives in one place and
 * stays consistent: every call is graceful when the path is null/blank or the file is already gone.
 *
 * This helper does NOT touch the database — callers remain responsible for removing the Room row.
 */
object ModelFileCleaner {

    private const val TAG = "ModelFileCleaner"

    /** Name of the folder under `filesDir` that holds imported models. */
    const val MODELS_DIR_NAME = "models"
    const val THUMBNAILS_DIR_NAME = "thumbnails"

    /**
     * Deletes the imported model at [filePath], which must live inside [modelsRoot]
     * (normally `filesDir/models`). Anything outside [modelsRoot] is left alone.
     *
     * - A file directly in [modelsRoot] (a .glb import) deletes just that file.
     * - A file inside a bundle folder `modelsRoot/<bundle>/...` (a .gltf import with its .bin and
     *   textures) deletes the whole bundle folder.
     *
     * No-op for a null/blank path or a missing file. Returns true only if something was deleted.
     */
    fun deleteModelFile(filePath: String?, modelsRoot: File): Boolean {
        if (filePath.isNullOrBlank()) return false
        return try {
            val target = deletionTarget(File(filePath), modelsRoot) ?: return false
            if (!target.exists()) return false
            deleteTree(target, modelsRoot)
        } catch (e: Exception) {
            DiagnosticsLogger.w(DiagTags.MODEL, "Model file deletion failed", e)
            false
        }
    }

    /** Refuse links anywhere in a bundle before deleting any of its files. */
    internal fun safeTree(target: File, root: File): List<File>? {
        val rootPath = root.canonicalFile.toPath()
        val pending = java.util.ArrayDeque<File>()
        val files = ArrayList<File>()
        pending.add(target)
        while (pending.isNotEmpty()) {
            val file = pending.removeLast()
            val path = file.toPath()
            if (java.nio.file.Files.isSymbolicLink(path)) return null
            val canonical = file.canonicalFile.toPath()
            if (canonical == rootPath || !canonical.startsWith(rootPath)) return null
            files.add(file)
            if (file.isDirectory) {
                val children = file.listFiles() ?: return null
                children.forEach { pending.add(it) }
            }
        }
        return files
    }

    internal fun deleteTree(target: File, root: File): Boolean {
        val files = safeTree(target, root) ?: return false
        for (file in files.asReversed()) {
            if (java.nio.file.Files.isSymbolicLink(file.toPath()) ||
                !file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())) return false
            if (!file.delete()) return false
        }
        return true
    }

    /**
     * Returns what deleting [file] should remove: the file itself when it sits directly in
     * [modelsRoot], its top-level bundle folder when nested deeper, or null when [file] is
     * not strictly inside [modelsRoot] (or is [modelsRoot] itself).
     */
    fun deletionTarget(file: File, modelsRoot: File): File? {
        val root = modelsRoot.canonicalFile
        val absolute = file.absoluteFile.toPath().normalize()
        if (!absolute.startsWith(root.toPath()) || absolute == root.toPath()) return null
        var cursor = absolute
        while (cursor != root.toPath()) {
            if (java.nio.file.Files.isSymbolicLink(cursor)) return null
            cursor = cursor.parent ?: return null
        }
        val canonical = file.canonicalFile
        var child: File = canonical
        var parent: File? = canonical.parentFile
        while (parent != null && parent != root) {
            child = parent
            parent = parent.parentFile
        }
        if (parent == null) return null // not under modelsRoot
        return child
    }

    /**
     * Deletes the thumbnail file at [filePath] from disk.
     * Silently ignores null/blank paths or files that don't exist.
     */
    fun deleteThumbnailFile(filePath: String?, thumbnailsRoot: File) {
        if (filePath.isNullOrBlank()) return
        try {
            val file = File(filePath)
            val target = deletionTarget(file, thumbnailsRoot) ?: return
            if (target != file.canonicalFile || java.nio.file.Files.isSymbolicLink(file.toPath())) return
            if (file.exists() && file.isFile) {
                val deleted = file.delete()
                if (!deleted) {
                    DiagnosticsLogger.w(DiagTags.MODEL, "Model thumbnail deletion failed file=${LogPrivacy.file(file.name)}")
                } else {
                    DevLog.d(TAG) { "Deleted thumbnail: ${file.name}" }
                }
            }
        } catch (e: Exception) {
            DiagnosticsLogger.w(DiagTags.MODEL, "Model thumbnail deletion failed", e)
        }
    }
}
