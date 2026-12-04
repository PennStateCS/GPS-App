package app.surrealar.ui.openinar

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class RegistrationStorageBudgetTest {
    @get:Rule val tmp=TemporaryFolder()
    private val mib=1024L*1024
    private val budget=RegistrationStorageBudget
    private val mode=RegistrationStorageBudget.Write.ORDINARY

    @Test fun countsAllStoresAndAtomicSidecars() {
        val root=tmp.newFolder().canonicalFile
        fun file(name:String,size:Int) {
            File(root,name).apply { parentFile!!.mkdirs();writeBytes(ByteArray(size)) }
        }
        file("registration_drafts/a.json",7)
        file("registration_drafts/a.json.bak",11)
        file("registration_archives/b.json",13)
        file("registration_history/owner/c.json.new",17)
        file("registration_abandoned/op.json",19)
        assertEquals(listOf(18L,13L,17L,19L),budget.countBytes(root))
    }

    @Test fun ordinaryWritesCannotUseJournalReserve() {
        val cap=128*mib
        val free=1024*mib
        budget.requireAdmission(95*mib,free,mib,mode,cap,false)
        assertTrue(runCatching {
            budget.requireAdmission(96*mib,free,mib,mode,cap,false)
        }.isFailure)
        budget.requireAdmission(96*mib,free,mib,RegistrationStorageBudget.Write.PREPARE_JOURNAL,cap,false)
        assertTrue(runCatching {
            budget.requireAdmission(cap,free,mib,RegistrationStorageBudget.Write.PREPARE_JOURNAL,cap,false)
        }.isFailure)
    }

    @Test fun completionMayExceedConfiguredLimitButNotPhysicalSpace() {
        val completion=RegistrationStorageBudget.Write.COMPLETE_EXISTING
        budget.requireAdmission(200*mib,100*mib,mib,completion,128*mib,true)
        assertTrue(runCatching { budget.requireAdmission(200*mib,100*mib,mib,completion,128*mib,false) }.isFailure)
        assertTrue(runCatching { budget.requireAdmission(200*mib,16*mib,mib,completion,128*mib,true) }.isFailure)
    }

    @Test fun recoveryEvidenceMayExceedLogicalBudgetButNotPhysicalSpace() {
        val recovery=RegistrationStorageBudget.Write.RECOVERY_EVIDENCE
        // A bounded terminal recovery write is admitted even far above the configured logical budget,
        // whether or not a record already exists, so an obsolete journal can always be resolved.
        budget.requireAdmission(500*mib,1024*mib,mib,recovery,128*mib,false)
        budget.requireAdmission(500*mib,1024*mib,mib,recovery,128*mib,true)
        // Physical free-space safety still applies: a recovery write cannot run the device out of space.
        assertTrue(runCatching { budget.requireAdmission(500*mib,16*mib,mib,recovery,128*mib,false) }.isFailure)
        // Ordinary and journal writes remain capped and cannot borrow the recovery exemption.
        assertTrue(runCatching { budget.requireAdmission(128*mib,1024*mib,mib,mode,128*mib,false) }.isFailure)
    }
}
