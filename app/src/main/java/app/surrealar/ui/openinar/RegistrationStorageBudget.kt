package app.surrealar.ui.openinar

import android.content.Context
import java.io.File

/** Shared admission control for private registration files. Never evicts records.
 * Includes temporary AtomicFile sidecars. Serializes admission and writing across stores.
 * Terminal updates to existing records may exceed the configured budget, but still require
 * physical space; a failed update must leave the original recovery evidence intact.
 */
internal object RegistrationStorageBudget {
    private const val MIB = 1024L * 1024
    private const val RESERVE = 32 * MIB
    private const val MIN_FREE = 16 * MIB
    private const val MAX_ENTRIES = 100000
    private val folders = listOf("registration_drafts","registration_archives","registration_history","registration_abandoned")
    private val lock = Any()
    val optionsMiB = listOf(128,256,512,1024)
    /** ORDINARY: a routine checkpoint, capped below the reserve. PREPARE_JOURNAL: a new durable
     * save journal, allowed into the reserve. COMPLETE_EXISTING: finalize a record already present.
     * RECOVERY_EVIDENCE: a single, bounded, terminal recovery write (obsolete-journal evidence) that
     * may exceed the configured logical budget so an obsolete journal is always resolvable, provided
     * physical storage is sufficient. RECOVERY_EVIDENCE is never used for ordinary or new records. */
    enum class Write { ORDINARY, PREPARE_JOURNAL, COMPLETE_EXISTING, RECOVERY_EVIDENCE }
    internal class AdmissionDenied(message:String):IllegalStateException(message)
    data class Usage(val drafts:Long,val archives:Long,val history:Long,val limit:Long,val free:Long,val abandoned:Long=0L) {
        val total get() = drafts + archives + history + abandoned
        fun format():String = buildString {
            fun mib(n:Long) = String.format(java.util.Locale.US,"%.1f MiB",n.toDouble()/MIB)
            appendLine("Registration file storage: ${mib(total)} / ${mib(limit)}")
            appendLine("  Drafts: ${mib(drafts)}")
            appendLine("  Snapshots: ${mib(archives)}")
            appendLine("  History: ${mib(history)}")
            appendLine("  Abandoned journal evidence: ${mib(abandoned)}")
            appendLine("  Journal reserve: ${mib(RESERVE)}")
            appendLine("  Device free space: ${mib(free)}")
            if (total >= limit-RESERVE || free < MIN_FREE+RESERVE)
                appendLine("Warning: ordinary registration writes may be blocked. Review saved records.")
            append("No automatic eviction. Database receipts and exported files are not included.")
        }
    }
    private fun prefs(ctx:Context) = ctx.getSharedPreferences("registration_storage_budget",Context.MODE_PRIVATE)
    fun limitMiB(ctx:Context):Int = prefs(ctx).getInt("limit_mib",256).takeIf { it in optionsMiB } ?: 256
    fun setLimitMiB(ctx:Context,value:Int) {
        require(value in optionsMiB)
        synchronized(lock) { check(prefs(ctx).edit().putInt("limit_mib",value).commit()) }
    }
    /** No symlink traversal or unbounded recursive walks. Unknown files count against the limit. */
    internal fun countBytes(root:File):List<Long> {
        var entries=0
        val canonicalRoot=root.canonicalFile
        return folders.map { name ->
            val dir=File(canonicalRoot,name)
            if (!dir.exists()) 0L else {
                val queue=java.util.ArrayDeque<Pair<File,Int>>()
                queue.add(dir to 0)
                var total=0L
                while(queue.isNotEmpty()) {
                    val (file,depth)=queue.removeFirst()
                    check(++entries<=MAX_ENTRIES && depth<=2) { "Registration inventory limit reached" }
                    check(file.canonicalFile==file.absoluteFile) { "Unexpected registration path" }
                    if(file.isDirectory) {
                        val children=requireNotNull(file.listFiles())
                        check(entries+queue.size+children.size<=MAX_ENTRIES)
                        children.forEach { queue.add(it to depth+1) }
                    } else {
                        check(file.isFile)
                        total=Math.addExact(total,file.length())
                    }
                }
                total
            }
        }
    }
    fun usage(ctx:Context):Usage = synchronized(lock) {
        val root=ctx.noBackupFilesDir
        val sizes=countBytes(root)
        Usage(sizes[0],sizes[1],sizes[2],limitMiB(ctx)*MIB,root.usableSpace,sizes[3])
    }
    internal fun requireAdmission(used:Long,free:Long,bytes:Long,mode:Write,limit:Long,existing:Boolean) {
        require(bytes in 1..(8*MIB) && used>=0 && free>=0 && limit>=RESERVE)
        // Physical free-space safety applies to every write, recovery included.
        if(free < bytes+MIN_FREE) throw AdmissionDenied("Insufficient free space for registration write")
        when(mode) {
            // Finalizing a record already on disk needs the record present and physical space,
            // but never a fresh logical-budget allocation.
            Write.COMPLETE_EXISTING -> check(existing) { "Missing record to finalize" }
            // A bounded terminal recovery write may exceed the logical budget (physical space is
            // still required above). Admission is reached only through the obsolete-journal
            // evidence path, so ordinary or unrelated records can never exploit it.
            Write.RECOVERY_EVIDENCE -> Unit
            Write.ORDINARY, Write.PREPARE_JOURNAL -> {
                val cap=if(mode==Write.ORDINARY) limit-RESERVE else limit
                if(used > cap-bytes) throw AdmissionDenied("Registration storage budget reached; review saved records")
            }
        }
    }

    /** Count the complete new file, not just its delta: AtomicFile needs both versions. */
    fun <T> write(root:File, target:File, bytes:Long, mode:Write, limit:Long, action:()->T):T =
        synchronized(lock) {
            // COMPLETE_EXISTING and RECOVERY_EVIDENCE are not capped against total usage, so the
            // full inventory scan is skipped; physical free space is still checked in requireAdmission.
            val used=if(mode==Write.COMPLETE_EXISTING || mode==Write.RECOVERY_EVIDENCE) 0L
                else countBytes(root).fold(0L) { a,b -> Math.addExact(a,b) }
            requireAdmission(used,root.usableSpace,bytes,mode,limit,
                target.isFile || File(target.path+".bak").isFile)
            action()
        }
    fun <T> write(ctx:Context,target:File,bytes:Long,mode:Write,action:()->T):T =
        write(ctx.noBackupFilesDir,target,bytes,mode,limitMiB(ctx)*MIB,action)
}
