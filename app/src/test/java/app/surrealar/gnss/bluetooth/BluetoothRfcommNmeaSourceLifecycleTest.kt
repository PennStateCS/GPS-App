package app.surrealar.gnss.bluetooth

import io.github.pennstatecs.geokit.gnss.link.GnssLinkLog
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic concurrency tests for [BluetoothRfcommNmeaSource]'s connect / read / cancel
 * lifecycle, made possible by the [RfcommTransport] seam (no radio, no `BluetoothSocket`). They pin
 * the P0 guarantees:
 *
 *  - **An in-flight connect is immediately cancellable** — [stop] and job cancellation both abort a
 *    blocking `connect()` by closing the socket that was published to `activeSocket` *before* the
 *    connect, not only a blocked read. (Regression guard: before the fix `activeSocket` was set only
 *    after a successful connect, so a hung connect waited out the full connect watchdog.)
 *  - **The connect watchdog fires on its deadline and never lingers** — a hung connect is closed
 *    after `connectTimeoutMs`; a fast connect proceeds well within it (the watchdog is cancelled the
 *    instant connect returns, so none accumulate across retries).
 *  - **The no-data watchdog** closes the socket after `noDataTimeoutMs` with no bytes.
 *  - **A valid NMEA stream is fused and published** through the Bluetooth path.
 *
 * These use real threads (Dispatchers.IO) and short real timeouts with generous await margins, so a
 * timing slip does not flake a pass/fail assertion.
 */
class BluetoothRfcommNmeaSourceLifecycleTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() { scope.cancel() }

    // ── test doubles ────────────────────────────────────────────────────────────────────────────

    /** An [InputStream] that blocks the reader until bytes are [feed]ed or it is [close]d (then EOF). */
    private class BlockingStream : InputStream() {
        private val lock = Object()
        private val buf = ArrayDeque<Int>()
        @Volatile private var closed = false
        fun feed(bytes: ByteArray) = synchronized(lock) {
            bytes.forEach { buf.addLast(it.toInt() and 0xFF) }
            lock.notifyAll()
        }
        override fun read(): Int = synchronized(lock) {
            while (buf.isEmpty() && !closed) lock.wait()
            if (buf.isEmpty()) -1 else buf.removeFirst()
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
            while (buf.isEmpty() && !closed) lock.wait()
            if (buf.isEmpty()) return -1
            var i = 0
            while (i < len && buf.isNotEmpty()) { b[off + i] = buf.removeFirst().toByte(); i++ }
            i
        }
        override fun close() = synchronized(lock) { closed = true; lock.notifyAll() }
    }

    /** A controllable [RfcommConnection]: [blockConnect] makes `connect()` wait until close/allow. */
    private class FakeConn(private val blockConnect: Boolean = false) : RfcommConnection {
        val connectCalls = AtomicInteger(0)
        val closeCalls = AtomicInteger(0)
        val connectEntered = CountDownLatch(1)
        @Volatile var closed = false
        val stream = BlockingStream()
        private val gate = CountDownLatch(1)

        override fun connect() {
            connectCalls.incrementAndGet()
            connectEntered.countDown()
            if (blockConnect) {
                gate.await()
                if (closed) throw java.io.IOException("socket closed during connect")
            }
        }
        override fun inputStream(): InputStream = stream
        override fun close() {
            closeCalls.incrementAndGet()
            closed = true
            gate.countDown()   // unblock a blocked connect()
            stream.close()     // unblock a blocked read()
        }
    }

    /** Hands out the supplied connections in order (one fresh socket per connect attempt). */
    private class FakeTransport(private val conns: List<RfcommConnection>) : RfcommTransport {
        constructor(conn: RfcommConnection) : this(listOf(conn))
        val prepareCalls = AtomicInteger(0)
        private val idx = AtomicInteger(0)
        override suspend fun prepare(): Prepared {
            prepareCalls.incrementAndGet()
            return Prepared.Ready("bt…test") { conns[minOf(idx.getAndIncrement(), conns.size - 1)] }
        }
    }

    private fun source(
        transport: RfcommTransport,
        connectTimeoutMs: Long = 5_000L,
        noDataTimeoutMs: Long = 10_000L,
        connectAttempts: Int = 1,
        monotonicNowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    ) = BluetoothRfcommNmeaSource(
        scope = scope,
        transport = transport,
        registry = DefaultNmeaRegistry.create(verifyChecksum = true),
        linkLog = GnssLinkLog(),
        provider = Provider.EXTERNAL_BT,
        monotonicNowMs = monotonicNowMs,
        connectAttempts = connectAttempts,
        connectBackoffMs = 10L,
        connectTimeoutMs = connectTimeoutMs,
        noDataTimeoutMs = noDataTimeoutMs,
    )

    private fun awaitTrue(timeoutMs: Long = 2_000L, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(5)
        }
        return cond()
    }

    // ── #7: an in-flight connect is cancellable ──────────────────────────────────────────────────

    @Test fun `stop closes the socket of an in-flight connect`() {
        val conn = FakeConn(blockConnect = true)
        val src = source(FakeTransport(conn), connectTimeoutMs = 60_000L) // watchdog must NOT be what saves us
        src.start()
        assertTrue("connect() should be entered and blocking", conn.connectEntered.await(2, TimeUnit.SECONDS))
        src.stop()
        assertTrue("stop() must close the connecting socket promptly", awaitTrue { conn.closeCalls.get() >= 1 })
        assertTrue("connection job must end promptly after stop", awaitTrue { !src.isConnectionActive() })
    }

    @Test fun `cancelling the scope closes the socket of an in-flight connect`() {
        val conn = FakeConn(blockConnect = true)
        val src = source(FakeTransport(conn), connectTimeoutMs = 60_000L)
        src.start()
        assertTrue(conn.connectEntered.await(2, TimeUnit.SECONDS))
        scope.cancel()
        assertTrue("job cancellation must close the connecting socket", awaitTrue { conn.closeCalls.get() >= 1 })
    }

    // ── #8: the connect watchdog ─────────────────────────────────────────────────────────────────

    @Test fun `connect watchdog closes a hung connect after the deadline on every attempt`() {
        val conns = List(3) { FakeConn(blockConnect = true) }
        val src = source(FakeTransport(conns), connectTimeoutMs = 150L, connectAttempts = 3)
        src.start()
        // Every attempt must hit its deadline and be closed, then the source gives up after N attempts.
        assertTrue("all 3 attempts time out and close", awaitTrue(5_000L) { conns.all { it.closeCalls.get() >= 1 } })
        conns.forEach { assertEquals("exactly one connect per fresh socket", 1, it.connectCalls.get()) }
        assertTrue("job ends after the bounded attempts", awaitTrue(5_000L) { !src.isConnectionActive() })
    }

    @Test fun `a fast connect proceeds well within the connect timeout`() {
        val conn = FakeConn(blockConnect = false) // connect returns immediately
        val src = source(FakeTransport(conn), connectTimeoutMs = 10_000L, noDataTimeoutMs = 60_000L)
        val start = System.currentTimeMillis()
        src.start()
        // inputStream() is only called once the socket is connected; assert that happens far below the timeout.
        assertTrue("connect completes", awaitTrue(2_000L) { conn.connectCalls.get() == 1 })
        assertTrue("must proceed to reading quickly, not wait out the watchdog",
            awaitTrue(3_000L) { System.currentTimeMillis() - start < 8_000L && src.isConnectionActive() })
    }

    // ── #10: the no-data watchdog ────────────────────────────────────────────────────────────────

    @Test fun `no-data watchdog closes a silent socket after the timeout`() {
        val conn = FakeConn(blockConnect = false)
        val src = source(FakeTransport(conn), noDataTimeoutMs = 300L)
        src.start()
        assertTrue("socket connects", awaitTrue { conn.connectCalls.get() == 1 })
        // No bytes are ever fed → the no-data watchdog must close the socket.
        assertTrue("silent link is dropped by the watchdog", awaitTrue(3_000L) { conn.closeCalls.get() >= 1 })
        assertTrue("read loop ends", awaitTrue(3_000L) { !src.isConnectionActive() })
    }

    // ── streaming sanity: a valid GGA is fused and published over the BT path ─────────────────────

    @Test fun `a valid NMEA sentence is parsed and published as a fix`() {
        val conn = FakeConn(blockConnect = false)
        val src = source(FakeTransport(conn), noDataTimeoutMs = 60_000L)
        src.start()
        assertTrue("socket connects", awaitTrue { conn.connectCalls.get() == 1 })
        // Standard, checksum-valid GGA (quality 1). Feed it once the read loop is up.
        assertTrue("stream becomes readable", awaitTrue { conn.closed.not() })
        conn.stream.feed("\$GPGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*47\r\n".toByteArray())
        assertTrue("a fix is published through the fuser", awaitTrue(3_000L) { src.parsedFixes().replayCache.isNotEmpty() })
        val fix = src.parsedFixes().replayCache.first()
        assertEquals(Provider.EXTERNAL_BT, fix.provider)
        src.stop()
    }
}
