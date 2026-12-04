package app.surrealar.ui.openinar

import app.surrealar.domain.model.PlacementOperationId
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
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
    private data class Checkpoint(val context:Context,val anchor:CoordinateEntity,val modelId:String,
        val hash:String,val pairs:List<RegistrationArchive.CapturedPair>,val placement:PlacementCheckpoint?,val generation:String?)
    internal data class SaveJournal(val context:Context,val anchor:CoordinateEntity,val modelId:String,
        val hash:String,val pairs:List<RegistrationArchive.CapturedPair>,val placement:PlacementCheckpoint,val generation:String)
    internal data class PlacementCheckpoint(val base:ModelPlacement,val globalScale:Float,
        val state:RegistrationPlacementDraft.State) {
        fun detached() = copy(state=state.copy(history=PrecisionMoveEditor.History(
            state.history.undo.toList(),state.history.redo.toList())))
    }
    private val lock=Any()
    private val pending=LinkedHashMap<String,Checkpoint>()
    private var draining=false
    // Process-wide exclusion; a recreated fragment cannot overwrite an in-flight save draft.
    private val saving=mutableSetOf<String>()
    private var maintenance = false

    // Retain only bounded failure metadata, not coordinates, callbacks, or UI references.
    // StateFlow survives view recreation; a later verified checkpoint clears the warning.
    internal enum class CheckpointFailure { STORAGE_LIMIT, PENDING_JOURNAL, WRITE_FAILED }
    private val _checkpointFailures=kotlinx.coroutines.flow.MutableStateFlow<Map<String,CheckpointFailure>>(emptyMap())
    val checkpointFailures:kotlinx.coroutines.flow.StateFlow<Map<String,CheckpointFailure>> = _checkpointFailures
    private fun reportCheckpoint(id:String,failure:CheckpointFailure?) {
        synchronized(lock) {
            val next=LinkedHashMap(_checkpointFailures.value)
            if(failure==null) next.remove(id) else {
                next.remove(id)
                next[id]=failure
                if(next.size>128) next.remove(next.keys.first())
            }
            _checkpointFailures.value=next.toMap()
        }
    }

    private fun file(context: Context, id: String): AtomicFile {
        val key = RegistrationStorageInventory.ownerKey(id)
        return AtomicFile(File(context.noBackupFilesDir, "registration_drafts/$key.json"))
    }

    fun checkpoint(context: Context, anchor: CoordinateEntity, modelId: String, hash: String,
        pairs: List<RegistrationArchive.CapturedPair>, placement:PlacementCheckpoint?=null,generation:String?=null) {
        val next=Checkpoint(context.applicationContext,anchor.copy(),modelId,hash,pairs.toList(),placement?.detached(),generation)
        val launchWorker=synchronized(lock) {
            // Replacing a pending value also replaces an older write with a deletion, or vice versa.
            if(anchor.id in saving) return
            pending[anchor.id]=next
            if(draining)false else { draining=true;true }
        }
        if(launchWorker)scope.launch { drain() }
    }

    /** One worker, at most one pending snapshot per anchor, plus one in-flight write.
     * The newest checkpoint wins, including empty-list deletion. All disk operations
     * (including load) run on the same non-suspending serialized IO dispatcher.
     */
    private fun drain() {
        while(true) {
            val next=synchronized(lock) {
                val entry=pending.entries.firstOrNull()
                if(entry==null) { draining=false;null }
                else entry.value.also { pending.remove(entry.key) }
            } ?: return
            write(next)
        }
    }

    private fun write(next:Checkpoint) {
        try { writeOrThrow(next) }
        catch(e:Exception) {
            reportCheckpoint(next.anchor.id,when(e) {
                is RegistrationStorageBudget.AdmissionDenied -> CheckpointFailure.STORAGE_LIMIT
                else -> CheckpointFailure.WRITE_FAILED
            })
            Log.w("RegistrationDraft","Could not checkpoint registration draft")
        }
    }

    private fun writeOrThrow(next:Checkpoint) {
            val target=file(next.context,next.anchor.id)
            if(exists(target) && read(next.context,next.anchor.id).has("pendingSave")) {
                reportCheckpoint(next.anchor.id,CheckpointFailure.PENDING_JOURNAL)
                return
            }
            if(next.pairs.isEmpty() && next.placement==null) {
                target.delete()
                check(!target.baseFile.exists() && !File(target.baseFile.path+".bak").exists() &&
                    !File(target.baseFile.path+".new").exists()) { "Could not clear registration draft" }
            }
            else {
                val record=RegistrationArchive.draft(next.anchor,next.modelId,next.hash,next.pairs)
                next.generation?.let { record.put("databaseGeneration",it) }
                next.placement?.let { p ->
                    record.put("sessionPlacement",RegistrationPlacementDraft.encode(
                        p.base,next.anchor.updatedAt,p.globalScale,p.state))
                }
                writeRecord(next.context,target,record,RegistrationStorageBudget.Write.ORDINARY)
            }
            reportCheckpoint(next.anchor.id,null)
    }

    private fun writeRecord(context:Context,target:AtomicFile,record:JSONObject,mode:RegistrationStorageBudget.Write) {
        val bytes=record.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_BYTES)
        val parent=requireNotNull(target.baseFile.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Could not create registration draft directory" }
        RegistrationStorageBudget.write(context,target.baseFile,bytes.size.toLong(),mode) {
            val stream=target.startWrite()
            try { stream.write(bytes);target.finishWrite(stream) }
            catch(e:Exception) { target.failWrite(stream);throw e }
            check(target.baseFile.length()==bytes.size.toLong() && target.readFully().contentEquals(bytes)) {
                "Registration draft write could not be verified"
            }
        }
    }

    /** Claim before launching asynchronous work, including across fragment recreation. */
    fun claimSave(id:String):Boolean = synchronized(lock) { !maintenance && saving.add(id) }
    fun releaseSave(id:String) { synchronized(lock) { saving.remove(id) } }
    fun saveInProgress(id:String):Boolean = synchronized(lock) { id in saving }

    /** No save or reconciliation can begin while a receipt-maintenance scan is in flight.
     * Checkpoints cannot introduce pending operation IDs. Inspect every physical sidecar as well
     * as the primary file, without AtomicFile recovery mutating evidence. Any ambiguity aborts. */
    suspend fun <T> withProtectedOperations(context: Context, action: suspend (Set<String>) -> T): T {
        synchronized(lock) {
            check(!maintenance && saving.isEmpty()) { "Registration save or maintenance is in progress" }
            maintenance = true
        }
        try {
            val protected = withContext(dispatcher) {
                val dir = File(context.noBackupFilesDir,"registration_drafts")
                val evidenceDir=File(context.noBackupFilesDir,"registration_abandoned")
                val records = (if (!dir.exists()) emptyList() else requireNotNull(dir.listFiles()).toList()) +
                    (if (!evidenceDir.exists()) emptyList() else requireNotNull(evidenceDir.listFiles()).toList())
                check(records.size <= 10000) { "Too many draft files for safe inspection" }
                val operations = mutableSetOf<String>()
                for (record in records) {
                    val parent=record.canonicalFile.parentFile
                    check(record.isFile && (parent==dir.canonicalFile || parent==evidenceDir.canonicalFile))
                    val pattern=if(parent==dir.canonicalFile) "[0-9a-f]{64}[.]json([.](bak|new))?"
                        else "[0-9a-f-]{36}(_[0-9a-f-]{36})?[.]json([.](bak|new))?"
                    check(record.name.matches(Regex(pattern)))
                    check(record.length() in 1..MAX_BYTES.toLong())
                    val parsed = record.inputStream().use(::readRecord)
                    if (parsed.has("pendingSave")) {
                        val op = parsed.get("pendingSave") as? String ?: error("Invalid operation")
                        check(PlacementOperationId.isReadable(op))
                        operations.add(op)
                    }
                }
                operations.toSet()
            }
            return action(protected)
        } finally { synchronized(lock) { maintenance = false } }
    }

    private fun exists(target:AtomicFile):Boolean =
        target.baseFile.exists() || File(target.baseFile.path+".bak").exists() ||
            File(target.baseFile.path+".new").exists()

    /**
     * Journal the exact adjustment and operation ID in the same atomic file as the draft.
     * No database write is permitted before this returns. An unresolved earlier operation
     * must be reconciled, not silently replaced.
     */
    suspend fun prepareSave(context:Context,anchor:CoordinateEntity,modelId:String,hash:String,
        pairs:List<RegistrationArchive.CapturedPair>,placement:PlacementCheckpoint,operationId:String,generation:String?=null) =
        withContext(dispatcher) {
            require(saveInProgress(anchor.id))
            if(generation==null) require(PlacementOperationId.isReadable(operationId))
            else PlacementOperationId.requireBound(operationId,generation)
            // The journal will contain the incoming placement, so the redundant ordinary checkpoint is
            // pulled out of the in-memory queue: it must not consume or block reserved journal capacity.
            // But that checkpoint is only *permanently* superseded once the journal is durably written
            // and verified. If preparation fails (storage admission, filesystem error, cancellation) the
            // latest recoverable edits are restored to memory for retry, the existing durable evidence is
            // left untouched, and the operator is told the edits are session-only.
            val superseded=synchronized(lock) { pending.remove(anchor.id) }
            try {
                val target=file(context,anchor.id)
                val previous=if(exists(target)) read(context,anchor.id) else null
                require(previous?.has("pendingSave")!=true) { "Previous placement save must be reconciled" }
                val record=RegistrationArchive.draft(anchor,modelId,hash,pairs)
                generation?.let { record.put("databaseGeneration",it) }
                if(pairs.isEmpty() && previous!=null && previous.optString("databaseGeneration", "") == (generation ?: "") &&
                    runCatching { RegistrationArchive.validateIdentity(previous,anchor,modelId,hash) }.isSuccess)
                    record.put("pairs",previous.getJSONArray("pairs"))
                record.put("sessionPlacement",RegistrationPlacementDraft.encode(
                        placement.base,anchor.updatedAt,placement.globalScale,placement.state))
                    .put("pendingSave",operationId)
                writeRecord(context,target,record,RegistrationStorageBudget.Write.PREPARE_JOURNAL)
                reportCheckpoint(anchor.id,null)
            } catch(e:Exception) {
                // Restore the latest recoverable checkpoint without forcing an ordinary write into
                // reserved journal capacity, and without clobbering a checkpoint that arrived in the
                // meantime (none can while the save lease is held). A later drain still refuses to
                // overwrite an unresolved journal (see writeOrThrow). Cancellation keeps the edits but
                // is not reported as a storage/write failure.
                if(superseded!=null) synchronized(lock) { pending.putIfAbsent(anchor.id,superseded) }
                if(e !is kotlinx.coroutines.CancellationException)
                    reportCheckpoint(anchor.id,when(e) {
                        is RegistrationStorageBudget.AdmissionDenied -> CheckpointFailure.STORAGE_LIMIT
                        else -> CheckpointFailure.WRITE_FAILED
                    })
                throw e
            }
        }

    /** Receipt lookup must be authoritative. A database read failure must propagate, never
     * masquerade as absence of a receipt. Reconciliation never applies an adjustment. */
    suspend fun reconcileSave(context:Context,id:String,generationCheck:(suspend () -> String)?=null,receiptLookup:suspend (String)->Boolean):JSONObject? {
        check(claimSave(id)) { "Placement save in progress" }
        try { return reconcileClaimedSave(context,id,generationCheck,receiptLookup) }
        finally { releaseSave(id) }
    }

    suspend fun reconcileClaimedSave(context:Context,id:String,generationCheck:(suspend () -> String)?=null,receiptLookup:suspend (String)->Boolean):JSONObject? {
            check(saveInProgress(id))
            val record=withContext(dispatcher) {
                synchronized(lock) { pending.remove(id) }?.let(::writeOrThrow)
                if(exists(file(context,id))) read(context,id) else null
            } ?: return null
            if (generationCheck != null && (record.has("sessionPlacement") || record.has("pendingSave")))
                requireGeneration(record,generationCheck())
            if(!record.has("pendingSave")) return record
            val operation=record.get("pendingSave") as? String ?: error("Invalid operation ID")
            require(PlacementOperationId.isReadable(operation))
            val committed=receiptLookup(operation)
            if (generationCheck != null) requireGeneration(record,generationCheck())
            return withContext(dispatcher) {
                val target=file(context,id)
                val latest=read(context,id)
                check(latest.get("pendingSave")==operation) { "Save journal changed" }
                latest.remove("pendingSave")
                if(committed) latest.remove("sessionPlacement")
                val reconciled=if(latest.getJSONArray("pairs").length()==0 && !latest.has("sessionPlacement")) {
                    target.delete()
                    check(!exists(target)) { "Could not clear committed journal" }
                    null
                } else {
                    writeRecord(context,target,latest,RegistrationStorageBudget.Write.COMPLETE_EXISTING)
                    latest
                }
                reportCheckpoint(id,null)
                reconciled
            }
    }

    /** Review only complete, unambiguous journal files. No receipt absence is inferred here. */
    internal data class ObsoleteJournal(val anchorId:String,val operationId:String,
        val generation:String?,val digest:String) {
        val label get() = "$anchorId — " + if(generation==null) "unknown generation" else "earlier generation"
    }
    private fun inspectObsolete(target:File,current:String):ObsoleteJournal? {
        if (!target.isFile || target.canonicalFile != target.absoluteFile ||
            File(target.path+".bak").exists() || File(target.path+".new").exists() ||
            target.length() !in 1..MAX_BYTES.toLong()) return null
        val bytes=readBounded(target)
        val record=readRecord(bytes.inputStream())
        if(record.getInt("version")!=RegistrationArchive.VERSION || !record.has("pendingSave")) return null
        val generation=if(record.has("databaseGeneration")) {
            val raw=record.get("databaseGeneration") as? String ?: return null
            require(java.util.UUID.fromString(raw).toString()==raw)
            raw
        } else null
        if(generation==current) return null
        val id=record.getJSONObject("anchor").getString("id")
        require(target.name==RegistrationStorageInventory.ownerKey(id)+".json")
        val op=record.get("pendingSave") as? String ?: return null
        require(PlacementOperationId.isReadable(op))
        val digest=MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return ObsoleteJournal(id,op,generation,digest)
    }

    suspend fun obsoleteJournals(context:Context,current:String):List<ObsoleteJournal> = withContext(dispatcher) {
        val dir=File(context.noBackupFilesDir,"registration_drafts")
        if(!dir.exists()) return@withContext emptyList()
        requireNotNull(dir.listFiles()).sortedBy { it.name }
            .asSequence().filter { it.name.matches(Regex("[0-9a-f]{64}[.]json")) }
            .take(200).mapNotNull { runCatching { inspectObsolete(it,current) }.getOrNull() }
            .take(100).toList()
    }

    /** Explicit abandonment only. Preserve original bytes in a separate non-restorable evidence
     * record before removing the active journal. Current-generation journals cannot be abandoned.
     * Receipt lookup is authoritative and never changes coordinates. The receipt remains protected
     * by the evidence file; normal recovery never reads this directory.
     */
    suspend fun abandonObsolete(context:Context,selected:ObsoleteJournal,
        currentGeneration:suspend ()->String,receiptLookup:suspend (String)->Boolean):Boolean {
        check(claimSave(selected.anchorId)) { "Registration operation in progress" }
        try {
            return withContext(dispatcher) {
                val target=file(context,selected.anchorId)
                val current=currentGeneration()
                check(inspectObsolete(target.baseFile,current)==selected) { "Journal changed; review again" }
                val committed=receiptLookup(selected.operationId)
                check(currentGeneration()==current) { "Database changed; review again" }
                val record=read(context,selected.anchorId)
                check(inspectObsolete(target.baseFile,current)==selected) { "Journal changed; review again" }
                val evidenceDir=File(context.noBackupFilesDir,"registration_abandoned")
                check(evidenceDir.isDirectory || evidenceDir.mkdirs())
                val evidence=AtomicFile(File(evidenceDir,selected.operationId+".json"))
                val original=readBounded(target.baseFile)
                require(original.size in 1..MAX_BYTES)
                val digest=MessageDigest.getInstance("SHA-256").digest(original)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                check(digest==selected.digest)
                // Preserve exact original journal rather than mutating the evidence payload. Resolving
                // an obsolete journal must stay possible even when the configured logical budget is
                // exhausted, so the single bounded evidence copy admits as a terminal recovery write;
                // physical free space is still required. An identical verified evidence file is not
                // rewritten, and a conflicting one aborts without touching the active journal.
                if(exists(evidence)) {
                    check(evidence.readFully().contentEquals(original)) { "Conflicting evidence" }
                } else {
                    RegistrationStorageBudget.write(context,evidence.baseFile,original.size.toLong(),
                        RegistrationStorageBudget.Write.RECOVERY_EVIDENCE) {
                        val stream=evidence.startWrite()
                        try { stream.write(original);evidence.finishWrite(stream) }
                        catch(e:Exception) { evidence.failWrite(stream);throw e }
                        check(evidence.readFully().contentEquals(original))
                    }
                }
                // Controls are retained, but the adjustment and operation cannot be recovered.
                record.remove("pendingSave")
                record.remove("sessionPlacement")
                record.put("abandonedOperation",selected.operationId)
                record.put("abandonedReceiptFound",committed)
                writeRecord(context,target,record,RegistrationStorageBudget.Write.COMPLETE_EXISTING)
                synchronized(lock) { pending.remove(selected.anchorId) }
                reportCheckpoint(selected.anchorId,null)
                true
            }
        } finally { releaseSave(selected.anchorId) }
    }

    internal fun requireGeneration(record:JSONObject,generation:String) {
        check(record.opt("databaseGeneration") == generation) {
            "Draft belongs to an earlier or unknown database generation; recover controls from calibration history instead"
        }
    }

    suspend fun discardOrphan(context: Context, selected: RegistrationOrphanReview.Candidate,
        whileOwnerAbsent: suspend (() -> Boolean) -> Boolean): Boolean {
        require(selected.kind == RegistrationOrphanReview.Kind.DRAFT)
        check(claimSave(selected.anchorId)) { "Registration operation in progress" }
        try {
            return withContext(dispatcher) {
                synchronized(lock) { pending.remove(selected.anchorId) }?.let(::writeOrThrow)
                whileOwnerAbsent {
                    RegistrationOrphanReview.deleteUnchanged(context.noBackupFilesDir,selected)
                }
            }
        } finally { releaseSave(selected.anchorId) }
    }

    /** Explicit deletion only. Pending or unreadable journals may contain the sole operation ID. */
    suspend fun discard(context: Context, id: String): Boolean {
        check(claimSave(id)) { "Placement save in progress" }
        try {
            return withContext(dispatcher) {
                synchronized(lock) { pending.remove(id) }?.let(::writeOrThrow)
                val target = file(context,id)
                if (!exists(target)) return@withContext false
                check(!read(context,id).has("pendingSave")) { "Resolve the pending placement save first" }
                target.delete()
                check(!exists(target)) { "Could not delete registration draft" }
                reportCheckpoint(id,null)
                true
            }
        } finally { releaseSave(id) }
    }

    suspend fun load(context: Context, id: String): JSONObject = withContext(dispatcher) {
        // If a checkpoint was enqueued while load was being dispatched, observe the
        // latest queued value for this anchor before reading disk. The worker can
        // neither race nor overwrite this write on the serialized dispatcher.
        synchronized(lock) { pending.remove(id) }?.let(::writeOrThrow)
        check(!saveInProgress(id)) { "Placement save in progress" }
        read(context,id).also { check(!it.has("pendingSave")) { "Save journal requires reconciliation" } }
    }

    /** Read a file fully while never allocating past the record ceiling, even if the file grows
     * after an earlier length() check. The bound is enforced during the read itself. */
    private fun readBounded(file:File):ByteArray = file.inputStream().use { input ->
        val out=java.io.ByteArrayOutputStream()
        val buf=ByteArray(8192)
        while(true) {
            val n=input.read(buf)
            if(n<0) break
            require(out.size()+n<=MAX_BYTES) { "Registration record exceeds size limit" }
            out.write(buf,0,n)
        }
        out.toByteArray()
    }

    private fun read(context:Context,id:String):JSONObject = file(context, id).openRead().use(::readRecord)

    private fun readRecord(stream:java.io.InputStream):JSONObject {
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
            return BoundedJson.parseObject(bytes.toString(Charsets.UTF_8), MAX_BYTES).also {
                require(it.getString("kind") == "registration_draft")
            }
        }
}
