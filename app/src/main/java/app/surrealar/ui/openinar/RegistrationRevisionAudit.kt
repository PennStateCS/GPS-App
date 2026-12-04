package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.domain.model.CoordinateModelLink
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Advisory, bounded audit of saved snapshots and drafts. Never repairs or deletes records.
 * Hashes actual model bytes, not cached metadata. History remains a separate audit trail. */
internal object RegistrationRevisionAudit {
    private const val MAX_RECORD = 8 * 1024 * 1024
    private const val MAX_RECORDS = 200
    private const val MAX_HASH_BYTES = 512L * 1024 * 1024
    enum class Finding { CURRENT, MISSING_ANCHOR, MISSING_MODEL, CHANGED_MODEL_LINK,
        CHANGED_MODEL_BYTES, CHANGED_ANCHOR, CHANGED_REFERENCE, MISSING_REFERENCE,
        STALE_GENERATION, UNKNOWN_GENERATION, UNVERIFIED, UNREADABLE, PENDING_SAVE }
    data class Report(val counts: Map<Finding,Int>, val truncated: Boolean) {
        fun format(): String = buildString {
            appendLine("Registration revision audit (drafts and snapshots)")
            for ((finding,count) in counts) appendLine("  ${finding.name.lowercase().replace('_',' ')}: $count")
            if (truncated) appendLine("Scan limit reached; remaining records not inspected.")
            append("Advisory only; matching provenance and bytes do not establish placement accuracy.")
        }
    }

    suspend fun scan(root: File, points: List<CoordinateEntity>, models: List<ModelEntity>, generation: String?): Report {
        val job = currentCoroutineContext()
        val byPoint = points.associateBy { it.id }
        val byModel = models.associateBy { it.id }
        val hashes = mutableMapOf<String,String?>()
        val counts = linkedMapOf<Finding,Int>()
        var remaining = MAX_HASH_BYTES
        var inspected = 0
        var truncated = false
        fun add(f: Finding) { counts[f] = (counts[f] ?: 0) + 1 }
        for (folder in listOf("registration_drafts","registration_archives")) {
            val dir = File(root,folder)
            if (!dir.exists()) continue
            val files = requireNotNull(dir.listFiles()) { "Could not list registration records" }
            val groups = files.groupBy { it.name.removeSuffix(".bak").removeSuffix(".new") }
            for ((name, group) in groups.toSortedMap()) {
                job.ensureActive()
                if (inspected++ >= MAX_RECORDS) { truncated = true; break }
                if (group.size != 1 || group.single().name != name ||
                    !name.matches(Regex("[0-9a-f]{64}[.]json"))) {
                    add(Finding.UNVERIFIED); continue
                }
                val file = group.single()
                try {
                    require(file.isFile && file.canonicalFile.parentFile == dir.canonicalFile)
                    require(file.length() in 1..MAX_RECORD.toLong())
                    val bytes = file.inputStream().use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            job.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            require(out.size() + n <= MAX_RECORD)
                            out.write(buffer,0,n)
                        }
                        out.toByteArray()
                    }
                    val record = BoundedJson.parseObject(bytes.toString(Charsets.UTF_8),MAX_RECORD)
                    val saved = record.getJSONObject("anchor")
                    val id = saved.getString("id")
                    require(name == RegistrationStorageInventory.ownerKey(id)+".json")
                    if (record.has("pendingSave")) add(Finding.PENDING_SAVE)
                    val point = byPoint[id]
                    if (point == null) { add(Finding.MISSING_ANCHOR); continue }
                    val modelId = record.getString("modelId")
                    if (CoordinateModelLink.resolveModelId(point.modelId,point.icon) != modelId) {
                        add(Finding.CHANGED_MODEL_LINK); continue
                    }
                    val model = byModel[modelId]
                    if (model == null) { add(Finding.MISSING_MODEL); continue }
                    if (!RegistrationArchive.matchesProvenance(saved,point)) { add(Finding.CHANGED_ANCHOR); continue }
                    if (record.has("sessionPlacement") || record.has("pendingSave")) {
                        val recorded = record.opt("databaseGeneration") as? String
                        if (recorded == null || generation == null) { add(Finding.UNKNOWN_GENERATION); continue }
                        if (recorded != generation) { add(Finding.STALE_GENERATION); continue }
                    }
                    val pairs = record.getJSONArray("pairs")
                    require(pairs.length() <= 10000)
                    var referenceProblem: Finding? = null
                    for (i in 0 until pairs.length()) {
                        job.ensureActive()
                        val reference = pairs.getJSONObject(i).getJSONObject("reference")
                        val current = byPoint[reference.getString("id")]
                        if (current == null) { referenceProblem = Finding.MISSING_REFERENCE; break }
                        if (!RegistrationArchive.matchesProvenance(reference,current)) {
                            referenceProblem = Finding.CHANGED_REFERENCE; break
                        }
                    }
                    if (referenceProblem != null) { add(referenceProblem); continue }
                    val path = File(model.filePath)
                    if (!path.isFile) { add(Finding.MISSING_MODEL); continue }
                    // Avoid trusting a cached hash if the file metadata changed during the scan.
                    val length = path.length()
                    val modified = path.lastModified()
                    val key = "${path.absolutePath}|$length|$modified"
                    val hash = if (hashes.containsKey(key)) hashes[key] else {
                        val computed = if (length in 1..remaining) {
                            remaining -= length
                            RegistrationArchive.sha256(path) { job.ensureActive() }.takeIf {
                                path.length() == length && path.lastModified() == modified
                            }
                        } else null
                        hashes[key] = computed
                        computed
                    }
                    if (hash == null) add(Finding.UNVERIFIED)
                    else if (hash != record.getString("modelSha256")) add(Finding.CHANGED_MODEL_BYTES)
                    else if (record.getInt("version") != RegistrationArchive.VERSION) add(Finding.UNVERIFIED)
                    else add(Finding.CURRENT)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { add(Finding.UNREADABLE) }
            }
            if (truncated) break
        }
        return Report(counts,truncated)
    }
}
