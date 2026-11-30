package app.surrealar.ui.openinar

/** Exact picking availability, independent of whether Filament can render the asset. */
internal enum class ModelGeometryAvailability(val explanation: String) {
    READY("Exact geometry is ready"),
    NOT_READY("Model geometry is still loading or not currently visible"),
    TEST_ASSET("Exact selection is unavailable for this test model"),
    UNSUPPORTED_FORMAT("Exact selection requires an embedded GLB model"),
    FILE_LIMIT("Exact selection is unavailable: GLB exceeds the 32 MiB indexing limit"),
    MESH_LIMIT("Exact selection is unavailable: mesh exceeds the current indexing cap (device and free-budget dependent; absolute ceilings are 200,000 vertices or 300,000 triangles)"),
    UNSUPPORTED_GEOMETRY("Exact selection is unavailable: geometry is unsupported or invalid"),
    EMPTY_GEOMETRY("Exact selection is unavailable: no static triangles"),
    INDEX_CAPACITY("Exact geometry is not indexed; an on-demand index is being requested"),
    MEMORY_LIMIT("Exact geometry cannot be indexed within the currently available retained-index budget"),
    INDEX_BUILDING("Building exact model geometry; tap again when ready"),
    MODEL_CHANGED("Model file changed since rendering; reopen AR before exact selection"),
    INVALID_TRANSFORM("Exact selection is unavailable: model placement transform is not valid");

    companion object {
        const val MAX_FILE_BYTES = 32 * 1024 * 1024
        const val MAX_VERTICES = 200_000
        const val MAX_TRIANGLES = 300_000
        const val EAGER_FILE_BYTES = 4 * 1024 * 1024
        const val EAGER_VERTICES = 20_000
        const val EAGER_TRIANGLES = 30_000

        fun preflight(testAsset: Boolean, fileName: String, size: Int): ModelGeometryAvailability = when {
            testAsset -> TEST_ASSET
            !fileName.endsWith(".glb", ignoreCase = true) -> UNSUPPORTED_FORMAT
            size > MAX_FILE_BYTES -> FILE_LIMIT
            else -> READY
        }

        // Reader currently exposes IllegalArgumentException rather than a typed budget failure.
        // Keep that compatibility detail here until the library exposes a typed extraction result.
        fun extractionFailure(error: Exception): ModelGeometryAvailability =
            if (error is IllegalArgumentException && error.message == "Mesh extraction budget exceeded")
                MESH_LIMIT else UNSUPPORTED_GEOMETRY
    }
}
