package app.surrealar.ui.openinar

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Private, append-only per-anchor event records. An application event is not a database save. */
internal object RegistrationHistory {
    const val MAX_RECORDS = 100
    const val MAX_RECORD_BYTES = 8L*1024*1024
    private fun key(id:String)=MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun dir(ctx:Context,id:String)=File(File(ctx.noBackupFilesDir,"registration_history"),key(id))
    data class Entry(val token:String,val timestamp:Long,val status:String,val solution:String,val record:JSONObject)
    @Synchronized fun append(ctx:Context,id:String,record:JSONObject):String {
        val token=UUID.randomUUID().toString()
        val d=dir(ctx,id).apply{mkdirs()}
        // No silent history eviction. User must explicitly remove entries.
        require((d.listFiles()?.count { it.extension=="json" } ?: 0) < MAX_RECORDS) { "History full" }
        write(d,token,record)
        return token
    }
    private fun write(d:File,token:String,record:JSONObject) {
        require(token.matches(Regex("[0-9a-f-]{36}")))
        val bytes=record.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size.toLong()<=MAX_RECORD_BYTES)
        val atomic=AtomicFile(File(d,"$token.json"));val out=atomic.startWrite()
        try {out.write(bytes);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
    }
    @Synchronized fun list(ctx:Context,id:String):List<Entry> =
        dir(ctx,id).listFiles().orEmpty().filter { it.extension=="json" && it.length() in 1..MAX_RECORD_BYTES }
            .mapNotNull { f -> try {
                val r=JSONObject(AtomicFile(f).readFully().toString(Charsets.UTF_8))
                Entry(f.nameWithoutExtension,r.getLong("eventAtMs"),r.getString("status"),r.getString("selectedSolution"),r)
            }catch(_:Exception){null} }.sortedByDescending { it.timestamp }
    @Synchronized fun delete(ctx:Context,id:String,token:String) {
        require(token.matches(Regex("[0-9a-f-]{36}")))
        AtomicFile(File(dir(ctx,id),"$token.json")).delete()
    }
    @Synchronized fun markApplied(ctx:Context,id:String,token:String) {
        val d=dir(ctx,id)
        require(token.matches(Regex("[0-9a-f-]{36}")))
        val f=File(d,"$token.json")
        val record=JSONObject(AtomicFile(f).readFully().toString(Charsets.UTF_8))
        require(record.getString("status")=="verified_pending_application")
        record.put("status","applied_session_only")
        record.put("appliedAtMs",System.currentTimeMillis())
        write(d,token,record)
    }
}
