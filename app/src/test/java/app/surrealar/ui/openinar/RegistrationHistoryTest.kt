package app.surrealar.ui.openinar

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The history is an audit trail, so the distinction between "applied", "refused after the record
 * was written" and "never completed" must survive a restart, and no record may become unreachable
 * while still consuming the capacity cap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegistrationHistoryTest {

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()
    private val id = "anchor-1"

    private fun pending(solution: String = "Translation only", at: Long = 1_000L) = JSONObject()
        .put("eventAtMs", at)
        .put("selectedSolution", solution)
        .put("status", RegistrationHistory.STATUS_PENDING)

    private fun dir(): File {
        // Mirror the production layout so a corrupt file can be planted.
        val key = java.security.MessageDigest.getInstance("SHA-256")
            .digest(id.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return File(File(ctx.noBackupFilesDir, "registration_history"), key)
    }

    @Test fun appendListRoundTripNewestFirst() {
        RegistrationHistory.append(ctx, id, pending("Translation only", 1_000L))
        RegistrationHistory.append(ctx, id, pending("Translation + heading", 3_000L))
        RegistrationHistory.append(ctx, id, pending("Robust heading", 2_000L))
        val list = RegistrationHistory.list(ctx, id)
        assertEquals(3, list.size)
        assertEquals(listOf(3_000L, 2_000L, 1_000L), list.map { it.timestamp })
        assertEquals("Translation + heading", list[0].solution)
        assertTrue(list.all { it.status == RegistrationHistory.STATUS_PENDING })
    }

    @Test fun markAppliedRecordsTheFinalVerification() {
        val token = RegistrationHistory.append(ctx, id, pending())
        RegistrationHistory.markApplied(ctx, id, token, 0.00042, 7)
        val e = RegistrationHistory.list(ctx, id).single()
        assertEquals(RegistrationHistory.STATUS_APPLIED, e.status)
        assertEquals(0.00042, e.record.getDouble("verificationMaxDifferenceM"), 1e-12)
        assertEquals(7, e.record.getInt("verificationCount"))
        assertTrue(e.record.has("appliedAtMs"))
    }

    @Test fun markRejectedIsDistinguishableFromAppliedAndFromPending() {
        val token = RegistrationHistory.append(ctx, id, pending())
        RegistrationHistory.markRejected(ctx, id, token, "Renderer verification failed")
        val e = RegistrationHistory.list(ctx, id).single()
        assertEquals(RegistrationHistory.STATUS_REJECTED, e.status)
        assertEquals("Renderer verification failed", e.record.getString("rejectionReason"))
        assertTrue(e.record.has("rejectedAtMs"))
    }

    /** A pending record must not silently become applied, and must not be finalized twice. */
    @Test fun onlyAPendingRecordMayReachATerminalStatus() {
        val token = RegistrationHistory.append(ctx, id, pending())
        RegistrationHistory.markApplied(ctx, id, token, 0.0, 1)
        assertTrue(runCatching { RegistrationHistory.markApplied(ctx, id, token, 0.0, 1) }.isFailure)
        assertTrue(runCatching { RegistrationHistory.markRejected(ctx, id, token, "late") }.isFailure)
        // Still exactly one record, still applied.
        assertEquals(RegistrationHistory.STATUS_APPLIED, RegistrationHistory.list(ctx, id).single().status)
    }

    @Test fun aPendingRecordStaysPendingAcrossAReload() {
        RegistrationHistory.append(ctx, id, pending())
        // list() is the only reader; re-reading is what a restart does.
        assertEquals(RegistrationHistory.STATUS_PENDING, RegistrationHistory.list(ctx, id).single().status)
    }

    /** The defect this pins: an unreadable file consumed a capacity slot but was invisible. */
    @Test fun unreadableRecordsAreSurfacedSoTheyCanBeDeleted() {
        val token = RegistrationHistory.append(ctx, id, pending())
        val d = dir()
        File(d, "11111111-1111-1111-1111-111111111111.json").writeText("{ not json")
        File(d, "22222222-2222-2222-2222-222222222222.json").writeText("")
        val list = RegistrationHistory.list(ctx, id)
        assertEquals(3, list.size)
        assertEquals(2, list.count { it.status == RegistrationHistory.STATUS_UNREADABLE })
        // And they are deletable, which is what frees the cap.
        list.filter { it.status == RegistrationHistory.STATUS_UNREADABLE }
            .forEach { RegistrationHistory.delete(ctx, id, it.token) }
        assertEquals(listOf(token), RegistrationHistory.list(ctx, id).map { it.token })
    }

    @Test fun deeplyNestedRecordIsReportedUnreadableRatherThanOverflowing() {
        RegistrationHistory.append(ctx, id, pending())
        val deep = "{\"a\":" + "[".repeat(200_000) + "]".repeat(200_000) + "}"
        File(dir(), "33333333-3333-3333-3333-333333333333.json").writeText(deep)
        val list = RegistrationHistory.list(ctx, id)
        assertEquals(1, list.count { it.status == RegistrationHistory.STATUS_UNREADABLE })
    }

    @Test fun capacityIsEnforcedAndEveryRecordRemainsListed() {
        repeat(RegistrationHistory.MAX_RECORDS) { RegistrationHistory.append(ctx, id, pending(at = it.toLong() + 1)) }
        assertTrue(runCatching { RegistrationHistory.append(ctx, id, pending()) }.isFailure)
        assertEquals(RegistrationHistory.MAX_RECORDS, RegistrationHistory.list(ctx, id).size)
    }

    @Test fun aNonUuidTokenIsRefusedOnEveryMutator() {
        assertTrue(runCatching { RegistrationHistory.delete(ctx, id, "../escape") }.isFailure)
        assertTrue(runCatching { RegistrationHistory.markApplied(ctx, id, "../escape", 0.0, 1) }.isFailure)
        assertTrue(runCatching { RegistrationHistory.markRejected(ctx, id, "../escape", "x") }.isFailure)
    }

    @Test fun historyIsPerAnchor() {
        RegistrationHistory.append(ctx, id, pending())
        assertEquals(0, RegistrationHistory.list(ctx, "other-anchor").size)
    }
}
