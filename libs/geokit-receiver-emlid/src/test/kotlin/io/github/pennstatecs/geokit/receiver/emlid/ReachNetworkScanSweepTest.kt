package io.github.pennstatecs.geokit.receiver.emlid

import io.github.pennstatecs.geokit.gnss.link.LinkLog
import io.github.pennstatecs.geokit.gnss.link.LinkLogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * [ReachNetworkScan] sweep / discover over a tiny loopback subnet (127.0.0.1–2, port 80 is whatever
 * the machine has: the assertions only rely on the sweep summary), the "subnet not computable" skip,
 * and [ReachNetworkScan.validateHttpService] response shapes against an in-process server.
 */
class ReachNetworkScanSweepTest {

    private class Lines : LinkLog {
        val lines: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override fun d(tag: String, message: () -> String) {}
        override fun i(tag: String, message: String) { lines += "I $tag $message" }
        override fun w(tag: String, message: String, throwable: Throwable?) { lines += "W $tag $message" }
        override fun logOnChange(tag: String, key: String, value: Any?, level: LinkLogLevel, throwable: Throwable?, message: () -> String) = true
        override fun every(tag: String, key: String, intervalMs: Long, level: LinkLogLevel, throwable: Throwable?, message: () -> String) = true
        override fun resetThrottles(keyPrefix: String) {}
    }

    /** A loopback server answering every request with [response] verbatim. */
    private fun rawServer(response: String): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { c ->
                    c.getInputStream().bufferedReader().readLine()
                    c.getOutputStream().write(response.toByteArray())
                    c.getOutputStream().flush()
                }
            }
        }
        return server
    }

    @Test fun sweep_unparsableAddress_isSkippedWithReason() = runBlocking {
        val log = Lines()
        val scan = ReachNetworkScan(log = log)
        scan.sweep("not-an-ip", "255.255.255.0", ReachDeviceSet(log))
        scan.sweep("192.168.1.10", "garbage", ReachDeviceSet(log))
        assertEquals(
            listOf(
                "W RECEIVER External receiver discovery HTTP sweep skipped: subnet not computable mask=255.255.255.0",
                "W RECEIVER External receiver discovery HTTP sweep skipped: subnet not computable mask=garbage",
            ),
            log.lines.toList(),
        )
    }

    @Test fun sweep_triesEveryHostOfTheSubnet_andLogsOneSummary() = runBlocking {
        val log = Lines()
        val found = ReachDeviceSet(log)
        val announced = Collections.synchronizedList(mutableListOf<ReachDevice>())
        withContext(Dispatchers.IO) {
            ReachNetworkScan(log = log).sweep("127.0.0.1", "255.255.255.252", found) { announced += it }
        }
        val summary = log.lines.single { it.contains("HTTP sweep completed") }
        assertTrue(summary, summary.startsWith("I RECEIVER External receiver discovery HTTP sweep completed swept=2 found="))
        val hits = summary.substringAfter("found=").toInt()
        assertEquals(hits, found.all().size)
        assertEquals(hits, announced.size)
        assertTrue(found.all().all { it.discoveryMethod == ReachNetworkScan.METHOD_HTTP_SWEEP })
    }

    @Test fun discover_sweepsTheLocalNetwork_andMapsToDiscoveredReceivers() = runBlocking {
        val log = Lines()
        val scan = ReachNetworkScan(localNetwork = { "127.0.0.1" to "255.255.255.252" }, profileKey = "reach_rs2_plus", log = log)
        val result = scan.discover(5_000)
        assertTrue(log.lines.toString(), log.lines.any { it.contains("HTTP sweep completed swept=2") })
        assertTrue(result.all { it.profileKey == "reach_rs2_plus" })
    }

    @Test fun discover_timeout_returnsWhatWasFoundSoFar() = runBlocking {
        val scan = ReachNetworkScan(localNetwork = { "127.0.0.1" to "255.255.255.0" }, log = Lines())
        val t0 = System.nanoTime()
        val result = scan.discover(1)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
        assertTrue(result.size <= 254)
    }

    @Test fun validate_keywordOnALaterLine_orRs2_isAReach() = runBlocking {
        val scan = ReachNetworkScan(log = Lines())
        rawServer("HTTP/1.0 200 OK\r\nServer: x\r\n\r\n<html>\r\n<body>Reach RS4</body>\r\n").use {
            assertTrue(scan.validateHttpService("127.0.0.1", it.localPort))
        }
        rawServer("HTTP/1.0 200 OK\r\n\r\nmodel: RS2+\r\n").use {
            assertTrue(scan.validateHttpService("127.0.0.1", it.localPort))
        }
    }

    /** Accepts a connection and holds it open without ever responding (for the stall / timeout path). */
    private fun silentServer(holdMs: Long = 3_000): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    c.getInputStream().read()  // consume a byte of the request, then stall
                    Thread.sleep(holdMs)
                }
            }
        }
        return server
    }

    /** Accepts, reads the request, then dribbles non-indicator bytes slowly, keeping the socket open. */
    private fun dribbleServer(byteGapMs: Long = 80, forMs: Long = 3_000): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    c.getInputStream().bufferedReader().readLine()
                    val out = c.getOutputStream()
                    val deadline = System.currentTimeMillis() + forMs
                    while (System.currentTimeMillis() < deadline) {
                        out.write('x'.code)   // no indicator, ever
                        out.flush()
                        Thread.sleep(byteGapMs)
                    }
                }
            }
        }
        return server
    }

    /** Writes the response in small fragments with a gap, so an indicator straddles reads. */
    private fun fragmentServer(parts: List<String>, gapMs: Long = 25): ServerSocket {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { c ->
                    c.getInputStream().bufferedReader().readLine()
                    val out = c.getOutputStream()
                    for (p in parts) {
                        out.write(p.toByteArray()); out.flush(); Thread.sleep(gapMs)
                    }
                }
            }
        }
        return server
    }

    @Test fun validate_silentServer_returnsFalseBoundedByTimeout() = runBlocking {
        silentServer().use { server ->
            val scan = ReachNetworkScan(log = Lines())
            val t0 = System.nanoTime()
            val result = withContext(Dispatchers.IO) { scan.validateHttpService("127.0.0.1", server.localPort) }
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertFalse("a silent server is not a Reach", result)
            assertTrue("bounded by the read timeout, took $ms ms", ms < 2_000)
        }
    }

    @Test fun validate_cancellation_closesSocketAndReturnsPromptly() = runBlocking {
        dribbleServer().use { server ->
            val scan = ReachNetworkScan(log = Lines())
            val job = launch(Dispatchers.IO) { scan.validateHttpService("127.0.0.1", server.localPort) }
            delay(120)  // let it connect and begin reading the dribble (would run to the ~600ms deadline)
            val t0 = System.nanoTime()
            job.cancelAndJoin()
            val ms = (System.nanoTime() - t0) / 1_000_000
            // With close-on-cancel the blocking read unblocks at once; without it the read would run
            // until the read-phase deadline. A bound well under that proves the socket was closed.
            assertTrue("cancel+join took $ms ms (should beat the read-phase deadline)", ms < 400)
        }
    }

    @Test fun validate_longSingleLineBody_overSocket() = runBlocking {
        val body = "a".repeat(3000) + "Reach Panel" + "b".repeat(3000)
        rawServer("HTTP/1.0 200 OK\r\n\r\n$body").use {
            assertTrue(ReachNetworkScan(log = Lines()).validateHttpService("127.0.0.1", it.localPort))
        }
    }

    @Test fun validate_slowFragmentedIndicatorAcrossReads_withinBudget() = runBlocking {
        // "Reach" is split across three fragments arriving 25 ms apart, well within the read budget.
        fragmentServer(listOf("HTTP/1.0 200 OK\r\n\r\n....Rea", "c", "h....")).use {
            assertTrue(ReachNetworkScan(log = Lines()).validateHttpService("127.0.0.1", it.localPort))
        }
    }

    @Test fun validate_findsIndicatorBeyondTenLinesWithinByteBudget() = runBlocking {
        // The scan is bounded by BYTES, not a fixed line count: the real Reach Panel (RS4 / RS4 Pro)
        // serves its HTML as one long line after the HTTP headers, so an indicator past line 10 — but
        // well within MAX_SCAN_CHARS — must still be found (see docs/validation, finding F1). This
        // replaces the earlier 10-line cap, which recognised the real device only by a one-line margin.
        val scan = ReachNetworkScan(log = Lines())
        val filler = (1..12).joinToString("") { "line $it\r\n" }
        rawServer("HTTP/1.0 200 OK\r\n$filler<title>Emlid</title>\r\n").use {
            assertTrue("the indicator after many lines is still read", scan.validateHttpService("127.0.0.1", it.localPort))
        }
        rawServer("").use {
            assertFalse("an empty response is not a Reach", scan.validateHttpService("127.0.0.1", it.localPort))
        }
    }
}
