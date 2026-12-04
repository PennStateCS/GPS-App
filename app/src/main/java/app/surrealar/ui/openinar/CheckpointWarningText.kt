package app.surrealar.ui.openinar

import app.surrealar.R

/**
 * Maps a recovery-checkpoint failure (O-4) to the compact persistent-warning string and its longer
 * guidance string. Pure and resource-only so the move panel's indicator is unit-testable without the
 * AR fragment. Every category is distinct and always speaks of the recovery *draft*, never a committed
 * placement — a recovery draft and a saved placement are different states.
 */
internal object CheckpointWarningText {
    data class Res(val message: Int, val guidance: Int)

    fun of(failure: RegistrationDraftStore.CheckpointFailure): Res = when (failure) {
        RegistrationDraftStore.CheckpointFailure.STORAGE_LIMIT ->
            Res(R.string.ar_checkpoint_warning_storage, R.string.ar_checkpoint_guidance_storage)
        RegistrationDraftStore.CheckpointFailure.PENDING_JOURNAL ->
            Res(R.string.ar_checkpoint_warning_pending, R.string.ar_checkpoint_guidance_pending)
        RegistrationDraftStore.CheckpointFailure.WRITE_FAILED ->
            Res(R.string.ar_checkpoint_warning_write, R.string.ar_checkpoint_guidance_write)
    }
}
