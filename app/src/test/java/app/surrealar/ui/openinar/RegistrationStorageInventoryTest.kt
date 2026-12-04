package app.surrealar.ui.openinar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RegistrationStorageInventoryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun classifiesOwnersAndGroupsAtomicSidecarsWithoutDeletingFiles() {
        val root = folder.root
        val live = RegistrationStorageInventory.ownerKey("live")
        val unlinked = RegistrationStorageInventory.ownerKey("unlinked")
        val absent = RegistrationStorageInventory.ownerKey("absent")
        val drafts = File(root,"registration_drafts").apply { mkdir() }
        val files = listOf("$live.json","$live.json.bak","$unlinked.json","$absent.json.new","unexpected")
            .map { File(drafts,it).apply { writeText("unchanged") } }
        File(root,"registration_history/$absent").mkdirs()
        File(root,"registration_archives").mkdirs()
        val report = RegistrationStorageInventory.scan(root,mapOf(live to true,unlinked to false))
        assertEquals(RegistrationStorageInventory.Counts(1,1,1,1),report.drafts)
        assertEquals(1,report.historyOwners.missingAnchor)
        assertEquals(0,report.archives.total)
        assertTrue(files.all { it.readText() == "unchanged" })
        assertTrue(report.format(42).contains("Durable save receipts: 42"))
    }
}
