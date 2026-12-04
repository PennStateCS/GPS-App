package app.surrealar.ui.openinar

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

    private fun file(context: Context, id: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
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
        catch(e:Exception) { Log.w("RegistrationDraft","Could not checkpoint registration draft") }
    }

    private fun writeOrThrow(next:Checkpoint) {
            val target=file(next.context,next.anchor.id)
            if(exists(target) && read(next.context,next.anchor.id).has("pendingSave")) return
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
                val records = if (!dir.exists()) emptyList() else requireNotNull(dir.listFiles()).toList()
                check(records.size <= 10000) { "Too many draft files for safe inspection" }
                val operations = mutableSetOf<String>()
                for (record in records) {
                    check(record.isFile && record.canonicalFile.parentFile == dir.canonicalFile)
                    check(record.name.matches(Regex("[0-9a-f]{64}[.]json([.](bak|new))?")))
                    check(record.length() in 1..MAX_BYTES.toLong())
                    val parsed = record.inputStream().use(::readRecord)
                    if (parsed.has("pendingSave")) {
                        val op = parsed.get("pendingSave") as? String ?: error("Invalid operation")
                        check(java.util.UUID.fromString(op).toString() == op)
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
            require(java.util.UUID.fromString(operationId).toString()==operationId)
            // The journal contains the incoming placement. A redundant ordinary
            // checkpoint must not consume or block reserved journal capacity.
            synchronized(lock) { pending.remove(anchor.id) }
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
            require(java.util.UUID.fromString(operation).toString()==operation)
            val committed=receiptLookup(operation)
            if (generationCheck != null) requireGeneration(record,generationCheck())
            return withContext(dispatcher) {
                val target=file(context,id)
                val latest=read(context,id)
                check(latest.get("pendingSave")==operation) { "Save journal changed" }
                latest.remove("pendingSave")
                if(committed) latest.remove("sessionPlacement")
                if(latest.getJSONArray("pairs").length()==0 && !latest.has("sessionPlacement")) {
                    target.delete()
                    check(!exists(target)) { "Could not clear committed journal" }
                    null
                } else {
                    writeRecord(context,target,latest,RegistrationStorageBudget.Write.COMPLETE_EXISTING)
                    latest
                }
            }
    }

    internal fun requireGeneration(record:JSONObject,generation:String) {
        check(record.opt("databaseGeneration") == generation) {
            "Draft belongs to an earlier or unknown database generation; recover controls from calibration history instead"
        }
    }

    suspend fun discardOrphan(context: Context, selected: RegistrationOrphanReview.Candidate,
        ownerAbsent: suspend () -> Boolean): Boolean {
        require(selected.kind == RegistrationOrphanReview.Kind.DRAFT)
        check(claimSave(selected.anchorId)) { "Registration operation in progress" }
        try {
            return withContext(dispatcher) {
                synchronized(lock) { pending.remove(selected.anchorId) }?.let(::writeOrThrow)
                check(ownerAbsent()) { "Anchor exists again; review storage" }
                RegistrationOrphanReview.deleteUnchanged(context.noBackupFilesDir,selected)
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
