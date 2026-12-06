package io.github.pennstatecs.geokit.receiver.emlid

import io.github.pennstatecs.geokit.gnss.link.GnssLinkLog
import io.github.pennstatecs.geokit.gnss.link.LinkLog
import io.github.pennstatecs.geokit.gnss.log.GnssLog
import io.github.pennstatecs.geokit.gnss.receiver.DiscoveredReceiver
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverDiscovery
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore   // suspends instead of blocking an IO thread
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStreamReader
import java.io.Reader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/** Log tag for the discovery debug lines (same as when this lived in the app's ReachDiscoveryHelper). */
internal const val DISCOVERY_TAG: String = "ReachDiscoveryHelper"

/**
 * Finds Emlid Reach receivers on the local network without Android: an HTTP sweep of the subnet
 * (port 80, 250 ms connect / 300 ms read, 32 hosts at a time, content checked for "reach" / "emlid" /
 * "rs2"), then a probe of ports 5000 and 9001 on each hit.
 *
 * A host that also has mDNS (Android's NsdManager) runs that first and uses [validateHttpService],
 * [probeBothPorts] and a shared [ReachDeviceSet] so both phases report the same results; [sweep] is the
 * fallback. As a [ReceiverDiscovery], [discover] runs the sweep alone.
 *
 * @param localNetwork the device's IPv4 address and netmask as dotted strings (either may be null when
 *   unknown), asked once per [discover].
 * @param profileKey the host's receiver-profile key reported for every receiver [discover] finds.
 * @param log where the RECEIVER discovery lines go.
 */
public class ReachNetworkScan(
    private val localNetwork: () -> Pair<String?, String?> = { null to null },
    private val profileKey: String? = null,
    private val log: LinkLog = GnssLinkLog(),
) : ReceiverDiscovery {

    public companion object {
        private const val HTTP_CONNECT_TIMEOUT_MS = 250  // 250ms for HTTP connections
        private const val HTTP_READ_TIMEOUT_MS = 300     // 300ms for HTTP reads
        private const val SUBNET_CONCURRENCY = 32
        /** Discovery method of receivers found by [sweep]. */
        public const val METHOD_HTTP_SWEEP: String = "http_sweep"

        /** Upper bound on characters scanned for a Reach indicator (the Reach Panel page is ~1 KB). */
        internal const val MAX_SCAN_CHARS: Int = 16 * 1024

        /** Characters read per [Reader.read] call: the scan reads fixed chunks, never a whole line. */
        internal const val READ_CHUNK_CHARS: Int = 1024

        /**
         * Overall wall-clock budget for the read phase (after connect), beyond the per-read socket
         * timeout. Bounds a server that dribbles the body across many short reads without ever matching.
         */
        internal const val READ_PHASE_DEADLINE_MS: Long = 2L * HTTP_READ_TIMEOUT_MS

        /** Case-insensitive substrings that identify a Reach device (RS2 / RS4 / RS4 Pro all covered). */
        private val INDICATORS: List<String> = listOf("reach", "emlid", "rs2", "rs4")

        /** Longest indicator, so the scan carries (len-1) chars between chunks to catch a split match. */
        private val LONGEST_INDICATOR: Int = INDICATORS.maxOf { it.length }

        /**
         * Scans an HTTP response for a Reach/Emlid/RS2/RS4 indicator, reading **fixed character chunks**
         * (never a whole line) until a match, EOF, [MAX_SCAN_CHARS], or [deadlineNanos]. Reading in chunks
         * means:
         *  * a single enormous line (or a body with no newline at all) can never be allocated whole — the
         *    old `readLine()` would buffer it entirely before the length check; and
         *  * an indicator split across two reads is still found, because the last [LONGEST_INDICATOR]-1
         *    characters of each chunk are carried into the next.
         *
         * This still finds the indicator when the Reach Panel serves its HTML as one long line after the
         * HTTP headers (real RS4 / RS4 Pro, firmware 34.8). `internal` for tests.
         */
        internal fun scanReachIndicators(reader: Reader, deadlineNanos: Long = Long.MAX_VALUE): Boolean {
            val chunk = CharArray(READ_CHUNK_CHARS)
            val carryLen = LONGEST_INDICATOR - 1
            var carry = ""
            var total = 0
            while (total < MAX_SCAN_CHARS) {
                if (System.nanoTime() > deadlineNanos) return false
                val toRead = minOf(chunk.size, MAX_SCAN_CHARS - total)
                val n = try {
                    reader.read(chunk, 0, toRead)
                } catch (_: Exception) {
                    return false  // read timeout / reset / closed socket: not a Reach we can confirm
                }
                if (n < 0) break      // EOF
                if (n == 0) continue
                total += n
                // carry (original case) + this chunk; indicatesReach lowercases the whole window.
                val window = if (carry.isEmpty()) String(chunk, 0, n) else carry + String(chunk, 0, n)
                if (indicatesReach(window)) return true
                carry = if (window.length > carryLen) window.substring(window.length - carryLen) else window
            }
            return false
        }

        private fun indicatesReach(text: String): Boolean {
            val lower = text.lowercase()
            return INDICATORS.any { lower.contains(it) }
        }
    }

    override suspend fun discover(timeoutMs: Long): List<DiscoveredReceiver> {
        val found = ReachDeviceSet(log)
        withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.IO) {
                val (ip, mask) = localNetwork()
                sweep(ip, mask, found)
            }
        }
        return found.all().map { it.toDiscoveredReceiver(profileKey) }
    }

    /**
     * Sweeps the subnet of [localIp] / [rawMask] (a missing or too-broad mask is taken as /24, and a
     * range over 512 hosts is cut to the first /24) and adds every Reach to [found]; [onNew] gets each
     * device [found] reports as new or changed. Returns when every host has been tried. Runs its probes
     * on the caller's dispatcher (use an IO one).
     */
    public suspend fun sweep(
        localIp: String?, rawMask: String?, found: ReachDeviceSet, onNew: (ReachDevice) -> Unit = {},
    ) {
        val effectiveMask = Ipv4Subnet.deriveEffectiveMask(localIp, rawMask)

        if (localIp == null || localIp == "0.0.0.0") {
            log.w("RECEIVER", "External receiver discovery HTTP sweep skipped: no valid local IP")
            return
        }

        val subnet = Ipv4Subnet.computeSubnet(localIp, effectiveMask)
        if (subnet == null) {
            log.w("RECEIVER", "External receiver discovery HTTP sweep skipped: subnet not computable mask=$effectiveMask")
            return
        }

        val (network, startHost, endHost) = Ipv4Subnet.capScanRangeIfTooLarge(subnet)
        GnssLog.d(DISCOVERY_TAG) { "HTTP sweep: $network (hosts $startHost..$endHost) mask=$effectiveMask" }

        coroutineScope {
            val sem = Semaphore(SUBNET_CONCURRENCY)
            val jobs = mutableListOf<Job>()
            // One summary line for the sweep instead of a line per host.
            val swept = java.util.concurrent.atomic.AtomicInteger(0)
            val hits = java.util.concurrent.atomic.AtomicInteger(0)
            for (i in startHost..endHost) {
                val ip = Ipv4Subnet.intToInet4StringBE(i)
                jobs += launch {
                    sem.acquire()
                    try {
                        val isReachDevice = validateHttpService(ip, 80)
                        swept.incrementAndGet()
                        if (isReachDevice) {
                            hits.incrementAndGet()
                            val (open5000, open9001) = probeBothPorts(ip)
                            val reachDevice = ReachDevice(
                                ip = ip,
                                hostname = null,
                                port5000Open = open5000,
                                port9001Open = open9001,
                                discoveryMethod = METHOD_HTTP_SWEEP
                            )
                            found.add(reachDevice)?.let(onNew)
                        }
                    } finally { sem.release() }
                }
            }
            jobs.joinAll()
            log.i("RECEIVER", "External receiver discovery HTTP sweep completed swept=${swept.get()} found=${hits.get()}")
        }
    }

    // ---- HTTP validation ----

    /**
     * True if an HTTP GET / on [ip]:[port] answers with a Reach page. The whole request is bounded:
     * [HTTP_CONNECT_TIMEOUT_MS] to connect, [HTTP_READ_TIMEOUT_MS] per read, and [READ_PHASE_DEADLINE_MS]
     * overall for the read phase. If the coroutine is cancelled (e.g. the [discover] timeout fires) the
     * socket is closed immediately so any in-flight blocking read returns at once instead of running out
     * the per-read timeout.
     */
    public suspend fun validateHttpService(ip: String, port: Int): Boolean = coroutineScope {
        val socket = Socket()
        // Close the socket the moment this scope is cancelled; a blocking Reader.read is not itself a
        // cancellation point, so closing the socket is what unblocks it.
        val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                runCatching { socket.close() }
            }
        }
        try {
            withContext(Dispatchers.IO) {
                try {
                    socket.soTimeout = HTTP_READ_TIMEOUT_MS
                    socket.connect(InetSocketAddress(ip, port), HTTP_CONNECT_TIMEOUT_MS)
                    val output = socket.getOutputStream()
                    val input = InputStreamReader(socket.getInputStream())

                    // Send tiny HTTP GET request.
                    val request = "GET / HTTP/1.0\r\nHost: $ip\r\n\r\n"
                    output.write(request.toByteArray())
                    output.flush()

                    // Scan the response, bounded by CHARACTERS and an overall read-phase deadline: the
                    // Reach Panel serves its HTML as one long line AFTER the HTTP headers (verified on RS4
                    // Pro firmware 34.8), so there is no useful line structure to lean on. socket.soTimeout
                    // bounds each read; MAX_SCAN_CHARS and the deadline bound a runaway / dribbling body.
                    val deadline = System.nanoTime() + READ_PHASE_DEADLINE_MS * 1_000_000L
                    scanReachIndicators(input, deadline)
                } catch (_: Exception) {
                    // Expected for almost every host in the sweep (nothing listening): no per-host log.
                    false
                }
            }
        } finally {
            canceller.cancel()
            runCatching { socket.close() }
        }
    }

    // ---- Port probing ----

    /** Whether ports 5000 and 9001 on [ip] accept a connection, probed in parallel. */
    public suspend fun probeBothPorts(ip: String): Pair<Boolean, Boolean> = withContext(Dispatchers.IO) {
        val p5000 = async { probePort(ip, 5000) }
        val p9001 = async { probePort(ip, 9001) }
        Pair(p5000.await(), p9001.await())
    }

    private suspend fun probePort(ip: String, port: Int): Boolean = withTimeoutOrNull(HTTP_READ_TIMEOUT_MS.toLong()) {
        try {
            Socket().use { s ->
                s.soTimeout = HTTP_CONNECT_TIMEOUT_MS
                s.connect(InetSocketAddress(ip, port), HTTP_CONNECT_TIMEOUT_MS)
                true
            }
        } catch (_: Exception) {
            false
        }
    } ?: false
}

/**
 * Reach receivers found so far, one per IP, shared by every discovery phase (mDNS, HTTP sweep).
 * Thread-safe.
 */
public class ReachDeviceSet(private val log: LinkLog = GnssLinkLog()) {
    private val byIp = ConcurrentHashMap<String, ReachDevice>()

    /**
     * Adds [device], merged with an earlier find of the same IP (hostname and SSID kept if known, port
     * flags OR-ed, latest method). Returns the merged device when it is new or changed — logged once —
     * and null when nothing changed.
     */
    public fun add(device: ReachDevice): ReachDevice? {
        val existing = byIp[device.ip]
        val merged = if (existing == null) {
            device
        } else {
            // merge: prefer hostname if present; OR the port flags
            ReachDevice(
                ip = device.ip,
                hostname = existing.hostname ?: device.hostname,
                port5000Open = existing.port5000Open || device.port5000Open,
                port9001Open = existing.port9001Open || device.port9001Open,
                discoveryMethod = device.discoveryMethod, // keep latest method
                wifiSsid = existing.wifiSsid ?: device.wifiSsid
            )
        }
        val first = byIp.put(device.ip, merged) == null
        if (first || merged != existing) {
            GnssLog.d(DISCOVERY_TAG) { "Reach discovered/updated: $merged" }
            // File log: no hostname or serial.
            log.i("RECEIVER", "External receiver discovered ip=${merged.ip} method=${merged.discoveryMethod} " +
                "port5000=${merged.port5000Open} port9001=${merged.port9001Open}")
            return merged
        }
        return null
    }

    /** Everything found so far. */
    public fun all(): List<ReachDevice> = byIp.values.toList()
}
