package io.github.pennstatecs.geokit.gnss.link.probe

import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.GGA_BAD_CS
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.GGA_FIX
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.GGA_NO_FIX
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.GSV
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.XyzParser
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.live
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifierTest.Companion.nmea
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** The TCP receiver probe against deterministic loopback servers. */
class NmeaTcpProbeTest {

    private val fast = NmeaProbeConfig(connectTimeoutMs = 2_000, observationWindowMs = 600, readTimeoutMs = 200)

    private fun probe(config: NmeaProbeConfig = fast, registry: io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry = live()) =
        NmeaTcpProbe(registry, config)

    /**
     * A one-shot receiver: writes [bytes], keeps the socket open for [holdMs], then closes it. After writing it reads
     * from the probe; [peerRead] gets that read's result (-1 = the probe closed its socket).
     */
    private class OneShot(val server: ServerSocket, bytes: ByteArray, holdMs: Long, delayMs: Long = 0) {
        val accepted = CountDownLatch(1)
        val done = CountDownLatch(1)
        val peerRead = AtomicInteger(Int.MIN_VALUE)
        init {
            Thread {
                runCatching {
                    server.accept().use { s ->
                        accepted.countDown()
                        if (delayMs > 0) Thread.sleep(delayMs)
                        s.getOutputStream().write(bytes); s.getOutputStream().flush()
                        s.soTimeout = holdMs.toInt().coerceAtLeast(1)
                        peerRead.set(try { s.getInputStream().read() } catch (_: Exception) { -2 })
                    }
                }
                done.countDown()
            }.apply { isDaemon = true; start() }
        }
    }

    private fun lines(vararg l: String) = l.joinToString("") { "$it\r\n" }.toByteArray(Charsets.ISO_8859_1)

    private inline fun <T> withServer(block: (ServerSocket) -> T): T = ServerSocket(0).use(block)

    @Test fun `NMEA with a position ends early and the socket is closed afterwards`() = runBlocking {
        withServer { server ->
            val peer = OneShot(server, lines(GSV, GGA_FIX), holdMs = 3_000)
            val r = runBlocking { probe(fast.copy(observationWindowMs = 5_000)).probe("127.0.0.1", server.localPort) }
            assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, r.verdict)
            assertEquals(NmeaProbeEnd.POSITION_RECEIVED, r.end)
            assertTrue(r.reachable)
            assertTrue("decided before the window: ${r.elapsedMs}", r.elapsedMs < 2_000)
            assertEquals(2, r.counters.validSentences)
            assertEquals(1, r.counters.positionSentences)
            assertTrue(r.counters.bytes > 0)
            assertNull(r.failure)
            assertTrue(peer.done.await(2, TimeUnit.SECONDS))
            assertEquals("the probe closed its socket", -1, peer.peerRead.get())
        }
    }

    @Test fun `refused connection is a connection failure`() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }     // nothing listens there any more
        val r = probe().probe("127.0.0.1", port)
        assertEquals(NmeaProbeVerdict.CONNECTION_FAILED, r.verdict)
        assertEquals(NmeaProbeEnd.CONNECT_FAILED, r.end)
        assertNotNull(r.failure)
        assertFalse(r.reachable)
    }

    @Test fun `connected without data waits for the whole window, bounded by the monotonic deadline`() = runBlocking {
        withServer { server ->
            OneShot(server, ByteArray(0), holdMs = 5_000)
            val r = runBlocking { probe().probe("127.0.0.1", server.localPort) }
            assertEquals(NmeaProbeVerdict.CONNECTED_NO_DATA, r.verdict)
            assertEquals(NmeaProbeEnd.WINDOW_ELAPSED, r.end)
            assertTrue("elapsed ${r.elapsedMs}", r.elapsedMs in 550..1_500)
            assertNull("read timeouts are not failures", r.failure)
        }
    }

    @Test fun `read timeouts keep waiting until data arrives within the window`() = runBlocking {
        withServer { server ->
            // readTimeout 100 ms, data after 400 ms: several read timeouts first.
            OneShot(server, lines(GGA_FIX), holdMs = 3_000, delayMs = 400)
            val r = runBlocking {
                probe(fast.copy(readTimeoutMs = 100, observationWindowMs = 3_000)).probe("127.0.0.1", server.localPort)
            }
            assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, r.verdict)
        }
    }

    @Test fun `valid NMEA without a position`() = runBlocking {
        withServer { server ->
            OneShot(server, lines(GGA_NO_FIX), holdMs = 3_000)
            val r = runBlocking { probe().probe("127.0.0.1", server.localPort) }
            assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, r.verdict)
            assertEquals(NmeaProbeEnd.EXPLICIT_NO_POSITION, r.end)
            assertTrue(r.reachable)
        }
        withServer { server ->
            OneShot(server, lines(GSV, GSV), holdMs = 0)
            val r = runBlocking { probe().probe("127.0.0.1", server.localPort) }
            assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, r.verdict)
            assertTrue(r.end == NmeaProbeEnd.END_OF_STREAM || r.end == NmeaProbeEnd.READ_FAILED)
        }
    }

    private fun single(bytes: ByteArray, config: NmeaProbeConfig = fast, registry: io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry = live()) =
        withServer { server ->
            OneShot(server, bytes, holdMs = 0)
            runBlocking { probe(config, registry).probe("127.0.0.1", server.localPort) }
        }

    @Test fun `unsupported, bad checksum, malformed and non-NMEA data`() {
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, single(lines(nmea("GPXYZ,1,2"))).verdict)
        assertEquals(NmeaProbeVerdict.BAD_CHECKSUM, single(lines(GGA_BAD_CS)).verdict)
        assertEquals(NmeaProbeVerdict.MALFORMED_NMEA, single(lines("\$hello", "\$GNGGA,1,2")).verdict)
        // RTCM-like binary (0xD3 preamble) with a stray newline: not NMEA, not claimed to be RTCM.
        val binary = byteArrayOf(0xD3.toByte(), 0x00, 0x13, 0x3E, 0xD0.toByte(), 0x0A, 0x7F, 0x01, 0x0A)
        val r = single(binary)
        assertEquals(NmeaProbeVerdict.NON_NMEA_DATA, r.verdict)
        assertEquals(2, r.counters.nonNmeaLines)
    }

    @Test fun `a partial last line is still evidence`() {
        val full = single(GGA_FIX.toByteArray(Charsets.ISO_8859_1))           // no newline, then EOF
        assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, full.verdict)
        assertEquals(1, full.counters.partialLines)
        val cut = single(GGA_FIX.dropLast(5).toByteArray(Charsets.ISO_8859_1))
        assertEquals(NmeaProbeVerdict.MALFORMED_NMEA, cut.verdict)
        assertEquals(1, cut.counters.partialLines)
    }

    @Test fun `an overlong line is bounded and classified by its first character`() {
        val longText = ByteArray(5_000) { 'A'.code.toByte() } + "\n".toByteArray() + lines(GSV)
        val r = single(longText, fast.copy(maxLineLength = 100))
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, r.verdict)
        assertEquals(1, r.counters.overlongLines)
        assertEquals(1, r.counters.nonNmeaLines)
        val dollar = single("$".toByteArray() + ByteArray(5_000) { 'B'.code.toByte() }, fast.copy(maxLineLength = 100))
        assertEquals(NmeaProbeVerdict.MALFORMED_NMEA, dollar.verdict)
        assertEquals(1, dollar.counters.overlongLines)
        assertEquals(1, dollar.counters.partialLines)
    }

    @Test fun `byte and line limits stop the probe with bounded input`() {
        val junk = ByteArray(2_000_000) { (it % 251).toByte() }
        val r = single(junk, fast.copy(maxBytes = 64 * 1024, observationWindowMs = 5_000))
        assertEquals(NmeaProbeEnd.LIMIT_REACHED, r.end)
        assertTrue("bytes ${r.counters.bytes}", r.counters.bytes <= 64 * 1024)
        assertEquals(NmeaProbeVerdict.NON_NMEA_DATA, r.verdict)

        val many = lines(*Array(50) { GGA_BAD_CS }, GGA_FIX)
        val limited = single(many, fast.copy(maxLines = 10, observationWindowMs = 5_000))
        assertEquals(NmeaProbeEnd.LIMIT_REACHED, limited.end)
        assertEquals(10, limited.counters.lines)
        assertEquals(NmeaProbeVerdict.BAD_CHECKSUM, limited.verdict)
    }

    @Test fun `EOF without data ends at once`() {
        val t0 = System.nanoTime()
        val r = single(ByteArray(0), fast.copy(observationWindowMs = 5_000))
        assertEquals(NmeaProbeVerdict.CONNECTED_NO_DATA, r.verdict)
        assertTrue(r.end == NmeaProbeEnd.END_OF_STREAM || r.end == NmeaProbeEnd.READ_FAILED)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3_000)
    }

    @Test fun `a vendor parser in the injected registry makes its sentence valid NMEA`() {
        val line = lines(nmea("GNXYZ,payload"))
        assertEquals(NmeaProbeVerdict.UNRECOGNISED_NMEA, single(line).verdict)
        assertEquals(NmeaProbeVerdict.NMEA_WITHOUT_POSITION, single(line, registry = live(mapOf("XYZ" to XyzParser))).verdict)
    }

    @Test fun `cancelling while reading closes the socket at once and rethrows cancellation`() = runBlocking {
        withServer { server ->
            val peer = OneShot(server, ByteArray(0), holdMs = 10_000)
            val job = async(Dispatchers.Default) {
                probe(fast.copy(observationWindowMs = 10_000, readTimeoutMs = 5_000)).probe("127.0.0.1", server.localPort)
            }
            assertTrue("connected", peer.accepted.await(5, TimeUnit.SECONDS))
            val t0 = System.nanoTime()
            job.cancel()
            withTimeout(2_000) { job.join() }
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_500)
            assertTrue(job.isCancelled)
            try { job.await(); fail("cancelled") } catch (_: CancellationException) { }
            assertTrue(peer.done.await(2, TimeUnit.SECONDS))
            assertEquals("EOF (closed), not a timeout", -1, peer.peerRead.get())
        }
    }

    /** A socket whose connect blocks until it is closed (a deterministic stand-in for a slow network). */
    private class HangingSocket : Socket() {
        val connecting = CountDownLatch(1)
        private val closed = CountDownLatch(1)
        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            connecting.countDown()
            closed.await(30, TimeUnit.SECONDS)
            throw SocketException("closed while connecting")
        }
        override fun close() { closed.countDown(); super.close() }
    }

    @Test fun `cancelling while connecting closes the socket and rethrows cancellation`() = runBlocking {
        val socket = AtomicReference<HangingSocket>()
        val p = NmeaTcpProbe(live(), fast.copy(connectTimeoutMs = 30_000), Dispatchers.IO) { HangingSocket().also(socket::set) }
        val job = async(Dispatchers.Default) { p.probe("127.0.0.1", 9) }
        withTimeout(5_000) { while (socket.get() == null) kotlinx.coroutines.delay(10) }
        assertTrue(socket.get().connecting.await(5, TimeUnit.SECONDS))
        job.cancel()
        withTimeout(2_000) { job.join() }
        assertTrue(job.isCancelled)
        assertTrue(socket.get().isClosed)
    }

    @Test fun `a connect failure that is not a cancellation is reported`() = runBlocking {
        val p = NmeaTcpProbe(live(), fast, Dispatchers.IO) {
            object : Socket() { override fun connect(endpoint: SocketAddress?, timeout: Int) = throw SocketException("unreachable") }
        }
        val r = p.probe("127.0.0.1", 9)
        assertEquals(NmeaProbeVerdict.CONNECTION_FAILED, r.verdict)
        assertTrue(r.failure is SocketException)
    }

    @Test fun `arguments and config are validated`() {
        for (bad in listOf<() -> Unit>(
            { NmeaProbeConfig(0, 1, 1) }, { NmeaProbeConfig(1, 0, 1) }, { NmeaProbeConfig(1, 1, 0) },
            { NmeaProbeConfig(1, 1, 1, maxLineLength = 1) }, { NmeaProbeConfig(1, 1, 1, maxLines = 0) },
            { NmeaProbeConfig(1, 1, 1, maxBytes = 0) },
            { runBlocking { probe().probe(" ", 9001) } }, { runBlocking { probe().probe("h", 0) } },
            { runBlocking { probe().probe("h", 65_536) } },
        )) {
            try { bad(); fail("expected IllegalArgumentException") } catch (_: IllegalArgumentException) { }
        }
    }
}
