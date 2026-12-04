package app.surrealar.ui.openinar

import android.content.Context
import app.surrealar.R
import app.surrealar.data.health.DataHealthChecker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One presentation layer for registration recovery and storage maintenance, shared by production
 * (AR move mode's "Saved registration records" dialog) and Developer Tools. Every operation goes
 * through the same [DataHealthChecker] / [RegistrationDraftStore] / [RegistrationStorageBudget] path,
 * so both interfaces enforce identical safety rules:
 *  - a pending/unresolved journal can never be deleted (abandonment preserves its bytes first);
 *  - selections are re-validated inside the operation before anything is removed;
 *  - obsolete-journal resolution is always possible, even at a full logical budget (bounded recovery
 *    write), while ordinary writes stay capped;
 *  - all filesystem/database work runs off the main thread.
 *
 * This helper only builds dialogs and reports results through [notify]; it holds no view or fragment
 * references across the asynchronous work. Callers pass a [CoroutineScope] tied to their lifecycle and
 * a [notify] sink that checks attachment before showing a message. [busy] lets a caller disable its
 * trigger control while a scan runs. Historical-receipt retirement ([retireReceipts]) is advanced
 * maintenance and is wired only from Developer Tools, not from the ordinary operator interface.
 */
internal object RegistrationMaintenanceUi {

    /** Read-only registration storage + revision-audit + budget report. */
    fun inspectStorage(context: Context, scope: CoroutineScope, health: DataHealthChecker,
        busy: (Boolean) -> Unit = {}, notify: (String) -> Unit) {
        val app = context.applicationContext
        busy(true)
        scope.launch {
            try {
                val report = health.registrationStorage(app)
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.reg_maint_storage_title)
                    .setMessage(report)
                    .setPositiveButton(R.string.reg_maint_close, null)
                    .show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify(context.getString(R.string.reg_maint_storage_unavailable)) }
            finally { busy(false) }
        }
    }

    /** Configured logical storage limit. Records are never auto-deleted when the limit changes. */
    fun configureBudget(context: Context, scope: CoroutineScope, notify: (String) -> Unit) {
        val app = context.applicationContext
        val choices = RegistrationStorageBudget.optionsMiB
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.reg_maint_budget_title)
            .setSingleChoiceItems(
                choices.map { context.getString(R.string.reg_maint_budget_mib, it) }.toTypedArray(),
                choices.indexOf(RegistrationStorageBudget.limitMiB(app))) { dialog, index ->
                dialog.dismiss()
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { RegistrationStorageBudget.setLimitMiB(app, choices[index]) }
                        notify(context.getString(R.string.reg_maint_budget_updated))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { notify(context.getString(R.string.reg_maint_budget_error)) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Review and safely resolve obsolete save journals from earlier database generations. Abandonment
     * preserves the original journal bytes as evidence before clearing the active journal and never
     * changes surveyed coordinates; it is re-validated against the live journal and generation.
     */
    fun resolveObsoleteJournals(context: Context, scope: CoroutineScope, health: DataHealthChecker,
        busy: (Boolean) -> Unit = {}, notify: (String) -> Unit) {
        val app = context.applicationContext
        busy(true)
        scope.launch {
            try {
                val journals = health.obsoleteRegistrationJournals(app)
                if (journals.isEmpty()) { notify(context.getString(R.string.reg_maint_obsolete_none)); return@launch }
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.reg_maint_obsolete_select)
                    .setItems(journals.map { it.label }.toTypedArray()) { _, index ->
                        val selected = journals[index]
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.reg_maint_obsolete_confirm_title)
                            .setMessage(context.getString(R.string.reg_maint_obsolete_confirm_message,
                                selected.label, selected.operationId))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.reg_maint_obsolete_abandon) { _, _ ->
                                scope.launch {
                                    try {
                                        health.abandonRegistrationJournal(app, selected)
                                        notify(context.getString(R.string.reg_maint_obsolete_done))
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { notify(context.getString(R.string.reg_maint_obsolete_blocked)) }
                                }
                            }.show()
                    }
                    .setNegativeButton(R.string.reg_maint_close, null)
                    .show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify(context.getString(R.string.reg_maint_obsolete_unavailable)) }
            finally { busy(false) }
        }
    }

    /** Review and delete private recovery records whose survey anchor no longer exists. The deletion
     * re-checks absence and record identity inside the database transaction before removing anything. */
    fun reviewOrphans(context: Context, scope: CoroutineScope, health: DataHealthChecker,
        busy: (Boolean) -> Unit = {}, notify: (String) -> Unit) {
        val app = context.applicationContext
        busy(true)
        scope.launch {
            try {
                val records = health.registrationOrphans(app)
                if (records.isEmpty()) { notify(context.getString(R.string.reg_maint_orphan_none)); return@launch }
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.reg_maint_orphan_select)
                    .setItems(records.map { it.label }.toTypedArray()) { _, index ->
                        val selected = records[index]
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.reg_maint_orphan_confirm_title)
                            .setMessage(context.getString(R.string.reg_maint_orphan_confirm_message, selected.label))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(R.string.reg_maint_delete) { _, _ ->
                                scope.launch {
                                    try {
                                        val removed = health.discardRegistrationOrphan(app, selected)
                                        notify(context.getString(
                                            if (removed) R.string.reg_maint_orphan_removed else R.string.reg_maint_orphan_ineligible))
                                    } catch (e: CancellationException) { throw e }
                                    catch (_: Exception) { notify(context.getString(R.string.reg_maint_orphan_blocked)) }
                                }
                            }.show()
                    }
                    .setNegativeButton(R.string.reg_maint_close, null)
                    .show()
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notify(context.getString(R.string.reg_maint_orphan_unavailable)) }
            finally { busy(false) }
        }
    }

    /** Advanced maintenance (Developer Tools only): retire historical placement receipts from earlier
     * generations. Current, legacy and journal-referenced receipts are always retained. */
    fun retireReceipts(context: Context, scope: CoroutineScope, health: DataHealthChecker, notify: (String) -> Unit) {
        val app = context.applicationContext
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.reg_maint_retire_title)
            .setMessage(R.string.reg_maint_retire_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.reg_maint_retire_button) { _, _ ->
                scope.launch {
                    try {
                        val removed = health.retireRegistrationReceipts(app)
                        notify(context.getString(R.string.reg_maint_retire_done, removed))
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { notify(context.getString(R.string.reg_maint_retire_blocked)) }
                }
            }.show()
    }

    /** Plain-language recovery guidance; no destructive action. */
    fun recoveryHelp(context: Context) {
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.reg_maint_help_title)
            .setMessage(R.string.reg_maint_help_message)
            .setPositiveButton(R.string.reg_maint_close, null)
            .show()
    }
}
