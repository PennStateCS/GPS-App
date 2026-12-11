package io.github.pennstatecs.geokit.gnss.link

import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Connection lifecycle of [TcpNmeaSource] against loopback sockets only (no real network): refused
 * connects, blank hosts, a failing line hook, stop() during a live stream, and the held-fix flush at
 * end of stream. Waits poll a condition with a deadline; nothing depends on a fixed sleep.
 */
class TcpNmeaSourceLifecycleTest {

    private class Lines(private val firstTimeOnly: Boolean = false) : LinkLog {
        // Safe to iterate while reader threads log (Collections.synchronizedList iteration needs external locking).
        val lines: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()
        private val seen = Collections.synchronizedSet(mutableSetOf<String>())
        override fun d(tag: String, message: () -> String) {}
        override fun i(tag: String, message: String) { lines += message }
        override fun w(tag: String, message: String, throwable: Throwable?) { lines += message }
        override fun logOnChange(tag: String, key: String, value: Any?, level: LinkLogLevel, throwable: Throwable?, message: () -> String): Boolean {
            if (firstTimeOnly && !seen.add(key)) return false
            lines += message(); return true
        }
        override fun every(tag: String, key: String, intervalMs: Long, level: LinkLogLevel, throwable: Throwable?, message: () -> String): Boolean {
            lines += message(); return true
        }
        override fun resetThrottles(keyPrefix: String) {}
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val servers = mutableListOf<ServerSocket>()

    @After fun tearDown() {
        scope.cancel()
        servers.forEach { runCatching { it.close() } }
    }

    private fun waitUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < end) { if (cond()) return true; Thread.sleep(10) }
        return cond()
    }

    private fun loopbackServer(): ServerSocket = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also { servers += it }

    /** A loopback port nobody listens on (bound, then closed). */
    private fun closedPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    private val gga1 = "\$GNGGA,120000.00,4807.038,N,01131.000,E,4,08,0.9,545.4,M,46.9,M,1.0,0001*52"
    private val gga2 = "\$GNGGA,120001.00,4807.038,N,01131.000,E,4,08,0.9,545.4,M,46.9,M,1.0,0001*53"
    private val gst1 = "\$GNGST,120000.00,0.5,,,,0.010,0.012,0.020"

    @Test
    fun `refused connect is logged once, then quietly, and the attempt ends`() {
        val log = Lines(firstTimeOnly = true)
        val port = closedPort()
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to port }, registry = DefaultNmeaRegistry.create(), linkLog = log)
        src.start()
        assertTrue(waitUntil(15_000) { log.lines.any { it.contains("connect failed") } })
        assertTrue(waitUntil(5_000) { !src.isConnectionActive() })
        // The failure reset the started flag, so a retry runs (and is not logged in full again).
        src.start()
        assertTrue(waitUntil(5_000) { !src.isConnectionActive() })
        assertEquals(1, log.lines.count { it.contains("connect failed") })
        assertFalse(log.lines.any { it.contains("socket connected") })
    }

    @Test
    fun `blank host is skipped like a missing endpoint`() {
        val log = Lines()
        val src = TcpNmeaSource(scope, endpoint = { "  " to 9000 }, registry = DefaultNmeaRegistry.create(), linkLog = log)
        src.start()
        assertTrue(waitUntil(2_000) { !src.isConnectionActive() })
        assertEquals(listOf("External receiver connect skipped: no host or port configured"), log.lines.toList())
    }

    @Test
    fun `a failing line hook never keeps the sentence from the fuser`() {
        val server = loopbackServer()
        val release = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    val out = c.getOutputStream().bufferedWriter()
                    out.write("$gga1\r\n$gga2\r\n"); out.flush()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        val log = Lines()
        val src = TcpNmeaSource(
            scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = log,
            onLine = { if (it.contains("120000.00")) throw IllegalStateException("hook failed") },
        )
        src.start()
        // Both GGAs reach the fuser: the host hook is isolated from the source's own processing (review 2026-11-28).
        assertTrue(waitUntil(5_000) { src.nmeaTimingStats().ggaCount == 2 })
        assertTrue(log.lines.any { it.contains("host callback (line) failed") })
        assertTrue(src.nmeaExtraStats().countByTag.isEmpty())
        release.countDown()
    }

    @Test
    fun `stop during a live stream closes the socket and clears the replayed fix`() {
        val server = loopbackServer()
        val peerClosed = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    val out = c.getOutputStream().bufferedWriter()
                    out.write("$gga1\r\n"); out.flush()
                    // Blocks until the source closes its end: EOF, or a reset on some platforms (Windows).
                    val r = runCatching { c.getInputStream().read() }
                    if (r.isFailure || r.getOrNull() == -1) peerClosed.countDown()
                }
            }
        }
        val src = TcpNmeaSource(
            scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(),
        )
        src.start()
        assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
        src.start()   // already started (connected): no second connection
        assertTrue(src.isConnectionActive())
        src.stop()
        assertFalse(src.isConnectionActive())
        assertTrue(src.parsedFixes().replayCache.isEmpty())
        assertEquals(0, src.nmeaTimingStats().ggaCount)
        assertTrue("socket closed by stop", peerClosed.await(5, TimeUnit.SECONDS))
        assertTrue(src.gsvStream().replayCache.isEmpty())
        assertTrue(src.rawNmeaEvents().replayCache.isEmpty())
        src.stop()   // idempotent
    }

    @Test
    fun `a throwing generation callback cannot skip stop's cleanup`() {
        val server = loopbackServer()
        val peerClosed = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    c.getOutputStream().bufferedWriter().apply { write("$gga1\r\n"); flush() }
                    val r = runCatching { c.getInputStream().read() }
                    if (r.isFailure || r.getOrNull() == -1) peerClosed.countDown()
                }
            }
        }
        val log = Lines()
        var calls = 0
        val src = TcpNmeaSource(
            scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = log,
            onConnectionGeneration = { if (++calls > 1) throw kotlinx.coroutines.CancellationException("callback failed on stop") },
        )
        src.start()
        assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
        src.stop()   // must not throw, and must still close, reset and clear
        assertFalse(src.isConnectionActive())
        assertTrue(src.parsedFixes().replayCache.isEmpty())
        assertEquals(0, src.nmeaTimingStats().ggaCount)
        assertTrue("socket closed by stop", peerClosed.await(5, TimeUnit.SECONDS))
        assertTrue(log.lines.any { it.contains("host callback (generation) failed") })
    }

    /**
     * Regression: start() used to guard only on a `started` flag set inside the launched coroutine, after
     * `endpoint()` returned, so two start() calls before that point launched two connections and stop()
     * closed only the second. start() now claims the connection synchronously.
     */
    @Test
    fun `two rapid start calls open a single connection`() {
        val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).also { servers += it }
        val accepted = java.util.concurrent.atomic.AtomicInteger()
        thread(isDaemon = true) {
            runCatching { while (true) { server.accept(); accepted.incrementAndGet() } }
        }
        val gate = CountDownLatch(1)
        val src = TcpNmeaSource(
            scope, endpoint = { gate.await(5, TimeUnit.SECONDS); "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(),
        )
        src.start()
        src.start()
        gate.countDown()
        assertTrue(waitUntil(5_000) { accepted.get() >= 1 })
        // Give a second connection, if any, the same chance to arrive as the first one had.
        waitUntil(1_000) { accepted.get() >= 2 }
        assertEquals(1, accepted.get())
        src.stop()
    }

    @Test
    fun `a fix held for its GST is flushed when the remote closes`() {
        val server = loopbackServer()
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    val out = c.getOutputStream().bufferedWriter()
                    // GGA 120001 expects a GST that never comes; then EOF.
                    out.write("$gst1\r\n$gga1\r\n$gga2\r\n"); out.flush()
                }
            }
        }
        val log = Lines()
        val src = TcpNmeaSource(
            scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = log,
        )
        src.start()
        assertTrue(waitUntil(5_000) { src.nmeaTimingStats().emittedFixCount == 2 })
        assertTrue(waitUntil(5_000) { log.lines.any { it.contains("TCP disconnected") } })
        assertTrue(log.lines.any { it.contains("closed by remote") })
        assertTrue(log.lines.any { it.contains("first NMEA sentence") })
    }

    @Test fun `reader stamps its generation before publishing fixes and reconnect advances it`() {
        val server = loopbackServer()
        val generations = Collections.synchronizedList(mutableListOf<Long>())
        val lineGenerations = Collections.synchronizedList(mutableListOf<Long>())
        thread(isDaemon = true) {
            runCatching {
                repeat(2) {
                    server.accept().use { c ->
                        c.getOutputStream().bufferedWriter().apply { write("$gga1\r\n"); flush() }
                        runCatching { c.getInputStream().read() }
                    }
                }
            }
        }
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(),
            monotonicNowMs = { 1234L }, onConnectionGeneration = { generations.add(it) },
            onTaggedLine = { _, generation -> lineGenerations.add(generation) })
        try {
            src.start()
            assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
            val old = src.parsedFixes().replayCache.single()
            assertEquals(generations.last(), old.provenance!!.connectionGeneration)
            assertEquals(1234L, old.provenance!!.arrivalMonotonicMs)
            assertEquals(generations.last(), lineGenerations.last())
            src.stop()
            src.start()
            assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
            val fresh = src.parsedFixes().replayCache.single()
            assertEquals(generations.last(), fresh.provenance!!.connectionGeneration)
            assertTrue(old.provenance!!.connectionGeneration != fresh.provenance!!.connectionGeneration)
            assertEquals(generations.last(), lineGenerations.last())
        } finally { src.stop() }
    }

    @Test fun `bounded reader discards oversized records and resumes at next line`() {
        val reader = BoundedNmeaLines(java.io.StringReader("123456789\r\nOK\nEND"),4)
        assertEquals("",reader.readLine())
        assertEquals("OK",reader.readLine())
        assertEquals("END",reader.readLine())
        assertEquals(null,reader.readLine())
    }

    @Test fun `bounded reader preserves partial sentence across timeout`() {
        val reader = object: java.io.Reader() {
            var i=0
            override fun read(cbuf:CharArray,off:Int,len:Int):Int {
                if(i==2){i++;throw java.net.SocketTimeoutException()}
                val text="AB?CD\n"
                if(i>=text.length)return -1
                cbuf[off]=text[i++];return 1
            }
            override fun close() {}
        }
        val lines=BoundedNmeaLines(reader,8)
        assertTrue(runCatching{lines.readLine()}.exceptionOrNull() is java.net.SocketTimeoutException)
        assertEquals("ABCD",lines.readLine())
    }

    // ------------------------------------------------------------------ 2026-11-29 lifecycle regressions

    /** Regression: cancelling the owning scope (not via stop()) left the socket open until the read timeout. */
    @Test fun `cancelling the owning scope closes a socket blocked in read promptly`() {
        val server = loopbackServer()
        val peerClosed = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    c.getOutputStream().bufferedWriter().apply { write("$gga1\r\n"); flush() }
                    val r = runCatching { c.getInputStream().read() }
                    if (r.isFailure || r.getOrNull() == -1) peerClosed.countDown()
                }
            }
        }
        val own = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val src = TcpNmeaSource(own, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(), readTimeoutMs = 30_000)
        src.start()
        assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
        val t0 = System.nanoTime()
        own.cancel()
        assertTrue("socket closed after scope cancel", peerClosed.await(3, TimeUnit.SECONDS))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
    }

    /** Regression: host callbacks ran under the lifecycle lock, so a slow callback blocked stop(). */
    @Test fun `a blocked line callback does not block stop`() {
        val server = loopbackServer()
        thread(isDaemon = true) {
            runCatching { server.accept().use { c -> c.getOutputStream().bufferedWriter().apply { write("$gga1\r\n"); flush() }; Thread.sleep(5_000) } }
        }
        val inCallback = CountDownLatch(1); val release = CountDownLatch(1)
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(),
            onLine = { inCallback.countDown(); release.await(5, TimeUnit.SECONDS) })
        src.start()
        assertTrue(inCallback.await(5, TimeUnit.SECONDS))
        val stopped = CountDownLatch(1)
        thread { src.stop(); stopped.countDown() }
        assertTrue("stop() completed while the callback was still blocked", stopped.await(2, TimeUnit.SECONDS))
        release.countDown()
        // The line that was in the callback belongs to a stopped generation: never fused or published.
        Thread.sleep(200)
        assertTrue(src.parsedFixes().replayCache.isEmpty())
        assertEquals(0, src.nmeaTimingStats().ggaCount)
    }

    /** Regression: a stream of discarded / non-NMEA records kept resetting the dead-link detection forever. */
    @Test fun `a stream with no NMEA sentences ends the connection`() {
        val server = loopbackServer()
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    val out = c.getOutputStream()
                    val junk = ("x".repeat(5_000) + "\n").toByteArray()
                    repeat(400) { out.write(junk); out.flush(); Thread.sleep(5) }
                }
            }
        }
        val log = Lines()
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = log, readTimeoutMs = 200)
        src.start()
        assertTrue(waitUntil(5_000) { log.lines.any { it.contains("carries no NMEA sentences") } })
        assertTrue(waitUntil(2_000) { !src.isConnectionActive() })
    }

    /**
     * Regression (§4): a continuous bad-checksum NMEA stream must trip the no-valid-NMEA deadline, just like a
     * garbage stream — only a checksum-VALID sentence proves the receiver is alive (mirrors the Bluetooth gate).
     */
    @Test fun `a continuous bad-checksum NMEA stream ends the connection`() {
        val server = loopbackServer()
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    val out = c.getOutputStream()
                    // Well-framed GGA sentences but with a deliberately wrong checksum (real checksum is *52).
                    val bad = ("\$GNGGA,120000.00,4807.038,N,01131.000,E,4,08,0.9,545.4,M,46.9,M,1.0,0001*00\r\n").toByteArray()
                    repeat(400) { out.write(bad); out.flush(); Thread.sleep(5) }
                }
            }
        }
        val log = Lines()
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = log, readTimeoutMs = 200)
        src.start()
        assertTrue(waitUntil(5_000) { log.lines.any { it.contains("carries no valid NMEA") } })
        assertTrue(waitUntil(2_000) { !src.isConnectionActive() })
    }

    /** Published fixes carry the arrival time of their own GGA line, read on the source's monotonic clock. */
    @Test fun `published fixes carry their line arrival time and generation`() {
        val server = loopbackServer()
        thread(isDaemon = true) {
            runCatching { server.accept().use { c -> c.getOutputStream().bufferedWriter().apply { write("$gga1\r\n"); flush() }; Thread.sleep(2_000) } }
        }
        val clock = java.util.concurrent.atomic.AtomicLong(5_000)
        val gens = Collections.synchronizedList(mutableListOf<Long>())
        val src = TcpNmeaSource(scope, endpoint = { "127.0.0.1" to server.localPort },
            registry = DefaultNmeaRegistry.create(verifyChecksum = false), linkLog = Lines(),
            monotonicNowMs = { clock.getAndAdd(1_000) }, onConnectionGeneration = { gens += it })
        try {
            src.start()
            assertTrue(waitUntil(5_000) { src.parsedFixes().replayCache.isNotEmpty() })
            val p = src.parsedFixes().replayCache.single().provenance!!
            assertEquals(gens.last(), p.connectionGeneration)
            assertTrue("arrival from the clock at line read: ${p.arrivalMonotonicMs}", p.arrivalMonotonicMs!! >= 5_000)
        } finally { src.stop() }
    }
}

