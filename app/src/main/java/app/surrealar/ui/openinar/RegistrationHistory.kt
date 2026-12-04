package app.surrealar.ui.openinar

import android.content.Context
import android.util.AtomicFile
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/**
 * Private, append-only per-anchor event records. An application event is not a database save.
 *
 * Status state machine. A record is written as [STATUS_PENDING] before the correction is applied,
 * then moved to exactly one terminal status:
 *
 *  - [STATUS_PENDING]  verified against the renderer, application not yet committed. On restart a
 *                      record still in this state has no confirmed outcome and is displayed as
 *                      [STATUS_INTERRUPTED].
 *  - [STATUS_APPLIED]  applied to the in-session placement. Says nothing about the saved placement
 *                      or about whether the correction is still in effect now (it can be undone).
 *  - [STATUS_REJECTED] a post-write check refused the application; nothing was applied.
 *  - [STATUS_UNREADABLE] synthetic, never written: reported by [list] for a file that cannot be
 *                      parsed, so the user can delete it instead of having it silently consume the
 *                      [MAX_RECORDS] cap.
 */
internal object RegistrationHistory {
    const val STATUS_PENDING = "verified_pending_application"
    const val STATUS_INTERRUPTED = "application_interrupted"
    private val activeApplications = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    const val STATUS_APPLIED = "applied_session_only"
    const val STATUS_REJECTED = "rejected_not_applied"
    const val STATUS_UNREADABLE = "unreadable"
    const val MAX_RECORDS = 100
    const val MAX_RECORD_BYTES = 8L*1024*1024
    /** Bound for the strict parser; a record is ASCII JSON, so one char per byte is the safe cap. */
    const val MAX_RECORD_CHARS = (MAX_RECORD_BYTES).toInt()
    private fun key(id:String)=MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun dir(ctx:Context,id:String)=File(File(ctx.noBackupFilesDir,"registration_history"),key(id))
    /** Small list-row metadata. Full archive payloads are loaded only after an operator selects a row. */
    data class Entry(val token:String,val timestamp:Long,val status:String,val solution:String,
        val verificationMaxDifferenceM:Double?)
    @Synchronized fun append(ctx:Context,id:String,record:JSONObject):String {
        val token=UUID.randomUUID().toString()
        val d=dir(ctx,id).apply{mkdirs()}
        // No silent history eviction. User must explicitly remove entries.
        require((d.listFiles()?.count { it.extension=="json" } ?: 0) < MAX_RECORDS) { "History full" }
        write(ctx,d,token,record,RegistrationStorageBudget.Write.ORDINARY)
        if (record.optString("status") == STATUS_PENDING) activeApplications.add(token)
        return token
    }
    enum class EditEvent(val label:String) {
        UNDO("Undo placement"), REDO("Redo placement"), RECOVER("Recover draft"),
        SAVE("Save placement")
    }

    /** An observed edit, not a calibration solution and never a restore source. */
    fun appendEdit(ctx:Context,id:String,event:EditEvent,at:Long):String =
        append(ctx,id,JSONObject().put("kind","registration_edit_event")
            .put("eventAtMs",at).put("selectedSolution",event.label)
            .put("status",if(event==EditEvent.SAVE)"database_save_confirmed" else "session_edit")
            .put("event",event.name))

    fun canRestoreControls(record:JSONObject):Boolean =
        record.optString("kind")!="registration_edit_event" && record.optJSONArray("pairs")!=null

    private fun write(ctx:Context,d:File,token:String,record:JSONObject,mode:RegistrationStorageBudget.Write) {
        require(token.matches(Regex("[0-9a-f-]{36}")))
        val bytes=record.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong()<=MAX_RECORD_BYTES)
        val target=File(d,"$token.json")
        RegistrationStorageBudget.write(ctx,target,bytes.size.toLong(),mode) {
            val atomic=AtomicFile(target);val out=atomic.startWrite()
            try {out.write(bytes);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
        }
    }
    /**
     * Every record for [id], newest first. A file that cannot be read is still reported, with
     * status [STATUS_UNREADABLE]: [append] counts every `.json` file against [MAX_RECORDS], so a
     * record hidden from this list would consume a slot the user could never free.
     */
    @Synchronized fun list(ctx:Context,id:String,checkpoint:()->Unit = {}):List<Entry> =
        dir(ctx,id).listFiles().orEmpty().filter { it.extension=="json" }
            .map { f ->
                checkpoint()
                val token=f.nameWithoutExtension
                val unreadable={ Entry(token,f.lastModified(),STATUS_UNREADABLE,"unknown",null) }
                if (!isSafeFileToken(token) || f.length() !in 1..MAX_RECORD_BYTES) unreadable() else try {
                    val r=readRecord(f)
                    Entry(token,r.getLong("eventAtMs").coerceAtLeast(0L),
                        displayStatus(token, r),r.getString("selectedSolution").take(120),
                        r.optDouble("verificationMaxDifferenceM").takeIf { it.isFinite() })
                }catch(_:Exception){ unreadable() }
            }.sortedWith(compareByDescending<Entry> { it.timestamp }.thenBy { it.token })

    fun displayStatus(token: String, record: JSONObject): String {
        val status = record.getString("status")
        return if (status == STATUS_PENDING && token !in activeApplications) STATUS_INTERRUPTED
        else status.take(48)
    }

    fun applicationFinished(token: String) {
        activeApplications.remove(token)
    }

    /** Load one complete record only after an explicit history-row selection. */
    @Synchronized fun load(ctx:Context,id:String,token:String):JSONObject {
        require(isSafeFileToken(token))
        val f=File(dir(ctx,id),"$token.json")
        require(f.isFile && f.length() in 1..MAX_RECORD_BYTES) { "History record is missing or too large" }
        return readRecord(f)
    }

    private fun readRecord(f:File):JSONObject = BoundedJson.parseObject(
        AtomicFile(f).readFully().toString(Charsets.UTF_8),MAX_RECORD_CHARS)

    private fun isSafeFileToken(token:String):Boolean = token.length<=128 &&
        token != "." && token != ".." && token.all { it.isLetterOrDigit() || it=='-' || it=='_' || it=='.' }
    @Synchronized fun delete(ctx:Context,id:String,token:String) {
        require(isSafeFileToken(token))
        require(token !in activeApplications) { "Application is still running" }
        AtomicFile(File(dir(ctx,id),"$token.json")).delete()
    }
    private fun readPending(ctx:Context,id:String,token:String):Pair<File,JSONObject> {
        require(token.matches(Regex("[0-9a-f-]{36}")))
        val d=dir(ctx,id)
        val record=BoundedJson.parseObject(
            AtomicFile(File(d,"$token.json")).readFully().toString(Charsets.UTF_8),MAX_RECORD_CHARS)
        // Only a pending record may reach a terminal status, so a double finalize is detectable
        // rather than silently rewriting an already applied or rejected event.
        require(record.getString("status")==STATUS_PENDING) { "Record is not pending application" }
        return d to record
    }

    /**
     * Terminal transition to [STATUS_APPLIED]. [verificationMaxDifferenceM] and
     * [verificationCount] record the FINAL renderer verification — the one taken immediately
     * before committing — not the earlier result that may have gone stale during persistence.
     */
    @Synchronized fun markApplied(ctx:Context,id:String,token:String,
        verificationMaxDifferenceM:Double,verificationCount:Int) {
        val (d,record)=readPending(ctx,id,token)
        record.put("status",STATUS_APPLIED)
        record.put("appliedAtMs",System.currentTimeMillis())
        record.put("verificationMaxDifferenceM",verificationMaxDifferenceM)
        record.put("verificationCount",verificationCount)
        write(ctx,d,token,record,RegistrationStorageBudget.Write.COMPLETE_EXISTING)
        activeApplications.remove(token)
    }

    /** Terminal transition to [STATUS_REJECTED]: a check after the record was written refused the
     * application, so nothing was applied. Keeps the audit trail append-only. */
    @Synchronized fun markRejected(ctx:Context,id:String,token:String,reason:String) {
        val (d,record)=readPending(ctx,id,token)
        record.put("status",STATUS_REJECTED)
        record.put("rejectedAtMs",System.currentTimeMillis())
        record.put("rejectionReason",reason)
        write(ctx,d,token,record,RegistrationStorageBudget.Write.COMPLETE_EXISTING)
        activeApplications.remove(token)
    }
}
