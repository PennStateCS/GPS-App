package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import java.io.File
import java.security.MessageDigest

/** Advisory selection, followed by exact-content comparison at deletion. Only absent anchors
 * are eligible: a broken model link alone is not permission to discard calibration evidence. */
internal object RegistrationOrphanReview {
    private const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_CANDIDATES = 100
    private const val MAX_INSPECTED = 200
    enum class Kind(val folder: String, val label: String) {
        DRAFT("registration_drafts","Recovery draft"),
        ARCHIVE("registration_archives","Calibration snapshot")
    }
    data class Candidate(val kind: Kind, val anchorId: String, val bytes: Long, val digest: String) {
        val label get() = "${kind.label} — $anchorId ($bytes bytes)"
    }

    private fun primary(root: File, kind: Kind, id: String): File =
        File(File(root,kind.folder),RegistrationStorageInventory.ownerKey(id)+".json")

    private fun inspect(file: File, kind: Kind): Candidate? {
        if (!file.isFile || file.canonicalFile != file.absoluteFile ||
            File(file.path+".bak").exists() || File(file.path+".new").exists() ||
            file.length() !in 1..MAX_BYTES.toLong()) return null
        val bytes = file.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(out.size()+n <= MAX_BYTES)
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        val record = BoundedJson.parseObject(bytes.toString(Charsets.UTF_8),MAX_BYTES)
        if (record.has("pendingSave")) return null
        if (record.optInt("version",-1) != RegistrationArchive.VERSION) return null
        val id = record.getJSONObject("anchor").getString("id")
        if (file.name != RegistrationStorageInventory.ownerKey(id)+".json") return null
        if (kind == Kind.DRAFT && record.optString("kind") != "registration_draft") return null
        if (kind == Kind.ARCHIVE && (record.has("kind") || !record.has("status") || !record.has("pairs"))) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return Candidate(kind,id,bytes.size.toLong(),digest)
    }

    fun list(root: File, currentIds: Set<String>): List<Candidate> {
        val keys = currentIds.mapTo(HashSet(),RegistrationStorageInventory::ownerKey)
        val result = mutableListOf<Candidate>()
        var inspected=0
        for (kind in Kind.entries) {
            val dir = File(root,kind.folder)
            if (!dir.exists()) continue
            val files = requireNotNull(dir.listFiles()).sortedBy { it.name }
            for (file in files) {
                if (result.size >= MAX_CANDIDATES) return result
                if (!file.name.matches(Regex("[0-9a-f]{64}[.]json")) ||
                    file.name.removeSuffix(".json") in keys) continue
                if (++inspected > MAX_INSPECTED) return result
                val candidate = runCatching { inspect(file,kind) }.getOrNull() ?: continue
                if (candidate.anchorId !in currentIds) result.add(candidate)
            }
        }
        return result
    }

    /** Caller must hold the corresponding store's write exclusion and recheck DB ownership. */
    fun deleteUnchanged(root: File, selected: Candidate): Boolean {
        val file = primary(root,selected.kind,selected.anchorId)
        val current = inspect(file,selected.kind) ?: return false
        check(current == selected) { "Record changed; review again" }
        check(file.delete() && !file.exists()) { "Could not delete selected record" }
        return true
    }
}
