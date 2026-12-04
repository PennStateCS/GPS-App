package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.domain.model.CoordinateModelLink
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.json.JSONObject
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
    /** [impacts] classifies what each inspected record's changes mean ([RegistrationProvenanceImpact]); records that
     * could not be read or verified are not classified. Findings and restore policy are unchanged by it. */
    data class Report(val counts: Map<Finding,Int>, val truncated: Boolean,
        val impacts: Map<RegistrationProvenanceImpact.Impact,Int> = emptyMap()) {
        fun format(): String = buildString {
            appendLine("Registration revision audit (drafts and snapshots)")
            for ((finding,count) in counts) appendLine("  ${finding.name.lowercase().replace('_',' ')}: $count")
            if (impacts.isNotEmpty()) {
                appendLine("What changed means (restore still requires matching provenance):")
                for (impact in RegistrationProvenanceImpact.Impact.entries) {
                    val count = impacts[impact] ?: continue
                    appendLine("  ${impact.name.lowercase().replace('_',' ')}: $count — ${RegistrationProvenanceImpact.explanation(impact)}")
                }
            }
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
        val impacts = linkedMapOf<RegistrationProvenanceImpact.Impact,Int>()
        fun add(f: Finding) { counts[f] = (counts[f] ?: 0) + 1 }
        fun impact(i: RegistrationProvenanceImpact.Impact?) { if (i != null) impacts[i] = (impacts[i] ?: 0) + 1 }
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
                    val notApplicable = RegistrationProvenanceImpact.Impact.NOT_APPLICABLE
                    if (point == null) { add(Finding.MISSING_ANCHOR); impact(notApplicable); continue }
                    val modelId = record.getString("modelId")
                    if (CoordinateModelLink.resolveModelId(point.modelId,point.icon) != modelId) {
                        add(Finding.CHANGED_MODEL_LINK); impact(notApplicable); continue
                    }
                    val model = byModel[modelId]
                    if (model == null) { add(Finding.MISSING_MODEL); impact(notApplicable); continue }
                    // Advisory: a record too malformed to classify keeps its finding and is simply not classified.
                    val provenanceImpact = runCatching { impactOf(record, point, ModelPlacement.resolve(point, model), byPoint) }.getOrNull()
                    if (!RegistrationArchive.matchesProvenance(saved,point)) {
                        add(Finding.CHANGED_ANCHOR); impact(provenanceImpact); continue
                    }
                    if (record.has("sessionPlacement") || record.has("pendingSave")) {
                        val recorded = record.opt("databaseGeneration") as? String
                        // The draft's session placement may rest on database values that have since changed.
                        val stale = provenanceImpact?.let { RegistrationProvenanceImpact.worst(listOf(it,
                            RegistrationProvenanceImpact.Impact.RECALCULATE)) }
                        if (recorded == null || generation == null) { add(Finding.UNKNOWN_GENERATION); impact(stale); continue }
                        if (recorded != generation) { add(Finding.STALE_GENERATION); impact(stale); continue }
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
                    if (referenceProblem != null) { add(referenceProblem); impact(provenanceImpact); continue }
                    val path = File(model.filePath)
                    if (!path.isFile) { add(Finding.MISSING_MODEL); impact(notApplicable); continue }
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
                    else if (hash != record.getString("modelSha256")) { add(Finding.CHANGED_MODEL_BYTES); impact(notApplicable) }
                    else if (record.getInt("version") != RegistrationArchive.VERSION) add(Finding.UNVERIFIED)
                    else { add(Finding.CURRENT); impact(provenanceImpact) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { add(Finding.UNREADABLE) }
            }
            if (truncated) break
        }
        return Report(counts,truncated,impacts)
    }

    /** Worst provenance and placement impact of one record against the current database (no model hashing). */
    internal fun impactOf(record: JSONObject, anchor: CoordinateEntity, placement: ModelPlacement,
        byPoint: Map<String,CoordinateEntity>): RegistrationProvenanceImpact.Impact {
        val impacts = ArrayList<RegistrationProvenanceImpact.Impact>()
        impacts += RegistrationProvenanceImpact.anchorImpact(RegistrationProvenanceImpact.changedFields(
            record.getJSONObject("anchor"), RegistrationArchive.provenance(anchor)))
        val pairs = record.getJSONArray("pairs")
        require(pairs.length() <= 10000)
        for (i in 0 until pairs.length()) {
            val reference = pairs.getJSONObject(i).getJSONObject("reference")
            val current = byPoint[reference.getString("id")]
            impacts += if (current == null) RegistrationProvenanceImpact.Impact.RECONFIRM_CONTROLS
            else RegistrationProvenanceImpact.referenceImpact(RegistrationProvenanceImpact.changedFields(
                reference, RegistrationArchive.provenance(current)))
        }
        impacts += RegistrationProvenanceImpact.placementImpact(record, placement)
        return RegistrationProvenanceImpact.worst(impacts)
    }
}
