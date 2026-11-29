package app.surrealar.ui.openinar

/** Exact picking availability, independent of whether Filament can render the asset. */
internal enum class ModelGeometryAvailability(val explanation: String) {
    READY("Exact geometry is ready"),
    NOT_READY("Model geometry is still loading or not currently visible"),
    TEST_ASSET("Exact selection is unavailable for this test model"),
    UNSUPPORTED_FORMAT("Exact selection requires an embedded GLB model"),
    FILE_LIMIT("Exact selection is unavailable: GLB exceeds the 4 MiB indexing limit"),
    MESH_LIMIT("Exact selection is unavailable: mesh exceeds the 20,000 vertex or 30,000 triangle limit"),
    UNSUPPORTED_GEOMETRY("Exact selection is unavailable: geometry is unsupported or invalid"),
    EMPTY_GEOMETRY("Exact selection is unavailable: no static triangles"),
    INDEX_CAPACITY("Exact selection is unavailable: four model indexes are already active; reopen AR with fewer models"),
    INVALID_TRANSFORM("Exact selection is unavailable: model placement transform is not valid");

    companion object {
        const val MAX_FILE_BYTES = 4 * 1024 * 1024
        const val MAX_VERTICES = 20_000
        const val MAX_TRIANGLES = 30_000
        const val MAX_ACTIVE_INDEXES = 4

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
