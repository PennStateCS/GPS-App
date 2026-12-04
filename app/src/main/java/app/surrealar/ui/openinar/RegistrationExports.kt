package app.surrealar.ui.openinar

import java.io.File
import java.util.concurrent.TimeUnit

/** Owns the temporary copies handed to Android's share sheet. */
internal object RegistrationExports {
    private val retentionMs = TimeUnit.HOURS.toMillis(24)
    private fun directory(cacheDir: File) = File(cacheDir, "registration_exports")

    fun create(cacheDir: File, suffix: String): File =
        File.createTempFile("registration-", suffix, directory(cacheDir).apply { mkdirs() })

    fun prune(cacheDir: File, nowMs: Long = System.currentTimeMillis()) {
        directory(cacheDir).listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith("registration-") &&
                (file.extension == "json" || file.extension == "csv" || file.extension == "txt") &&
                file.lastModified() < nowMs - retentionMs
            ) {
                file.delete()
            }
        }
    }
}
