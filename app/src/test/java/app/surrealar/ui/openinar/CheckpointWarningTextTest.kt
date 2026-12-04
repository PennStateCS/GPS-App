package app.surrealar.ui.openinar

import org.junit.Assert.*
import org.junit.Test

/** O-4: the persistent checkpoint-failure indicator maps each failure category to a distinct
 * recovery-draft message and guidance, so a change of category is visibly different and no category
 * is unlabelled. (The move panel's view wiring is verified by compilation of the generated binding.) */
class CheckpointWarningTextTest {
    @Test fun eachFailureMapsToADistinctRecoveryMessageAndGuidance() {
        val all = RegistrationDraftStore.CheckpointFailure.entries.map { CheckpointWarningText.of(it) }
        assertTrue("every category must have a message and guidance", all.all { it.message != 0 && it.guidance != 0 })
        assertEquals("messages must be distinct per category", all.size, all.map { it.message }.toSet().size)
        assertEquals("guidance must be distinct per category", all.size, all.map { it.guidance }.toSet().size)
        assertEquals(app.surrealar.R.string.ar_checkpoint_warning_storage,
            CheckpointWarningText.of(RegistrationDraftStore.CheckpointFailure.STORAGE_LIMIT).message)
        assertEquals(app.surrealar.R.string.ar_checkpoint_warning_pending,
            CheckpointWarningText.of(RegistrationDraftStore.CheckpointFailure.PENDING_JOURNAL).message)
        assertEquals(app.surrealar.R.string.ar_checkpoint_warning_write,
            CheckpointWarningText.of(RegistrationDraftStore.CheckpointFailure.WRITE_FAILED).message)
    }
}
