package io.github.pennstatecs.geokit.gnss.log

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gating and throttling of the inline [GnssLog] helpers and the default-argument channels. */
class GnssLogGatingTest {

    private class Recording(override var enabled: Boolean, private val due: Boolean = true) : GnssLogger {
        val lines = mutableListOf<String>()
        val throwables = mutableListOf<Throwable?>()
        override fun d(tag: String, message: String) { lines += "D/$tag: $message" }
        override fun i(tag: String, message: String) { lines += "I/$tag: $message" }
        override fun w(tag: String, message: String, throwable: Throwable?) { lines += "W/$tag: $message"; throwables += throwable }
        override fun e(tag: String, message: String, throwable: Throwable?) { lines += "E/$tag: $message"; throwables += throwable }
        override fun diagnostic(tag: String, message: String, level: DiagnosticLevel, throwable: Throwable?) {
            lines += "DIAG-$level/$tag: $message"; throwables += throwable
        }
        override fun isDue(key: String, intervalMs: Long): Boolean = due
        override fun trace(area: String, message: String) { lines += "[$area] $message" }
    }

    @After fun tearDown() = GnssLog.uninstall()

    @Test
    fun `lambda helpers write only while enabled and never build the message otherwise`() {
        val off = Recording(enabled = false).also { GnssLog.install(it) }
        var built = 0
        GnssLog.d("T") { built++; "d" }
        GnssLog.i("T") { built++; "i" }
        GnssLog.w("T") { built++; "w" }
        GnssLog.dEvery("T", "k") { built++; "de" }
        GnssLog.event("a") { built++; "ev" }
        GnssLog.every("k", "a") { built++; "e" }
        GnssLog.d("T", "plain")
        assertEquals(0, built)
        assertTrue(off.lines.isEmpty())

        val on = Recording(enabled = true).also { GnssLog.install(it) }
        GnssLog.d("T") { "d" }
        GnssLog.i("T") { "i" }
        GnssLog.w("T") { "w" }
        GnssLog.dEvery("T", "k", 1_000L) { "de" }
        GnssLog.event("a") { "ev" }
        GnssLog.every("k", "a") { "e" }
        GnssLog.d("T", "plain")
        assertEquals(listOf("D/T: d", "I/T: i", "W/T: w", "D/T: de", "[a] ev", "[a] e", "D/T: plain"), on.lines)
    }

    @Test
    fun `throttled helpers skip the message when the key is not due`() {
        val r = Recording(enabled = true, due = false).also { GnssLog.install(it) }
        var built = false
        GnssLog.dEvery("T", "k") { built = true; "x" }
        GnssLog.every("k", "a", 5L) { built = true; "y" }
        assertFalse(built)
        assertTrue(r.lines.isEmpty())
    }

    @Test
    fun `plain channels pass through regardless of enabled, with default throwables`() {
        val r = Recording(enabled = false).also { GnssLog.install(it) }
        val boom = IllegalStateException("x")
        GnssLog.i("T", "i")
        GnssLog.w("T", "w")
        GnssLog.e("T", "e")
        GnssLog.e("T", "e2", boom)
        GnssLog.diagnostic("D", "info")
        GnssLog.diagnosticWarn("D", "warn")
        GnssLog.diagnosticError("D", "err")
        GnssLog.diagnosticError("D", "err2", boom)
        assertEquals(
            listOf("I/T: i", "W/T: w", "E/T: e", "E/T: e2", "DIAG-INFO/D: info", "DIAG-WARN/D: warn", "DIAG-ERROR/D: err", "DIAG-ERROR/D: err2"),
            r.lines,
        )
        assertEquals(listOf(null, null, boom, null, null, null, boom), r.throwables)
    }

    @Test
    fun `no-op logger accepts every call`() {
        val n = GnssLogger.NoOp
        assertFalse(n.enabled)
        assertFalse(n.isDue("k", 1L))
        n.d("T", "m"); n.i("T", "m"); n.w("T", "m", null); n.e("T", "m", null)
        n.diagnostic("T", "m", DiagnosticLevel.ERROR, null); n.trace("a", "m")
        assertEquals(15_000L, GnssLog.DEFAULT_INTERVAL_MS)
    }
}
