package app.surrealar.ui.openinar

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** A single private checkpoint per model anchor. Queued writes survive view teardown. */
internal object RegistrationDraftStore {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private fun file(context: Context, id: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return AtomicFile(File(context.noBackupFilesDir, "registration_drafts/$key.json"))
    }

    fun checkpoint(context: Context, anchor: CoordinateEntity, modelId: String, hash: String,
        pairs: List<RegistrationArchive.CapturedPair>) {
        val app = context.applicationContext
        scope.launch {
            try {
                val target = file(app, anchor.id)
                if (pairs.isEmpty()) {
                    target.delete()
                } else {
                    val bytes = RegistrationArchive.draft(anchor, modelId, hash, pairs)
                        .toString().toByteArray()
                    require(bytes.size <= MAX_BYTES)
                    val stream = target.startWrite()
                    try {
                        stream.write(bytes)
                        target.finishWrite(stream)
                    } catch (e: Exception) {
                        target.failWrite(stream)
                        throw e
                    }
                }
            } catch (e: Exception) {
                // A checkpoint failure must not disrupt the live registration session.
                Log.w("RegistrationDraft", "Could not checkpoint registration draft")
            }
        }
    }

    suspend fun load(context: Context, id: String): JSONObject = withContext(dispatcher) {
        file(context, id).openRead().use { stream ->
            val content = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                require(content.size() + count <= MAX_BYTES)
                content.write(buffer, 0, count)
            }
            val bytes = content.toByteArray()
            require(bytes.size in 1..MAX_BYTES)
            BoundedJson.parseObject(bytes.toString(Charsets.UTF_8), MAX_BYTES).also {
                require(it.getString("kind") == "registration_draft")
            }
        }
    }
}
