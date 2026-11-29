package io.github.pennstatecs.geokit.gnss.link.probe

import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException


/**
 * Timeouts and bounds of one [NmeaTcpProbe]. Every time is in milliseconds. The host chooses the values (SurReal AR:
 * 4 s connect, 5 s window, 3 s read timeout); the limits default to sizes no NMEA stream needs in a few seconds.
 *
 * @property connectTimeoutMs TCP connect timeout.
 * @property observationWindowMs how long to read after connecting, measured on a monotonic clock (`System.nanoTime`).
 * @property readTimeoutMs the longest single blocking read (socket `SO_TIMEOUT`); each read is also capped at the time
 *   left in the window. A read timeout is not a failure: reading continues until the window ends.
 * @property maxLineLength characters kept per line; a longer line is counted as overlong and classified by its first
 *   character only (binary data without newlines cannot grow memory).
 * @property maxLines lines read before the probe stops and decides from what it has.
 * @property maxBytes bytes read before the probe stops and decides from what it has.
 */
public data class NmeaProbeConfig @JvmOverloads constructor(
    val connectTimeoutMs: Int,
    val observationWindowMs: Long,
    val readTimeoutMs: Int,
    val maxLineLength: Int = DEFAULT_MAX_LINE_LENGTH,
    val maxLines: Int = DEFAULT_MAX_LINES,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
) {
    init {
        require(connectTimeoutMs > 0) { "connectTimeoutMs must be > 0" }
        require(observationWindowMs > 0) { "observationWindowMs must be > 0" }
        require(readTimeoutMs > 0) { "readTimeoutMs must be > 0" }
        require(maxLineLength >= 16) { "maxLineLength must be >= 16" }
        require(maxLines > 0) { "maxLines must be > 0" }
        require(maxBytes > 0) { "maxBytes must be > 0" }
    }

    public companion object {
        /** Well above NMEA's 82 characters, for long vendor sentences. */
        public const val DEFAULT_MAX_LINE_LENGTH: Int = 1024
        public const val DEFAULT_MAX_LINES: Int = 10_000
        public const val DEFAULT_MAX_BYTES: Long = 1L shl 20
    }
}

/** Why a probe stopped reading. */
public enum class NmeaProbeEnd {
    /** The connection was never established. */
    CONNECT_FAILED,
    /** A sentence with a position arrived: no more reading needed. */
    POSITION_RECEIVED,
    /** A valid GGA/RMC explicitly reported no position: reachable, no more reading needed. */
    EXPLICIT_NO_POSITION,
    /** The observation window elapsed. */
    WINDOW_ELAPSED,
    /** The peer closed the stream (EOF). */
    END_OF_STREAM,
    /** A read failed (connection reset, socket closed by the peer abruptly…). */
    READ_FAILED,
    /** [NmeaProbeConfig.maxLines] or [NmeaProbeConfig.maxBytes] was reached. */
    LIMIT_REACHED,
}

/**
 * What a probe found. [failure] is the exception behind [NmeaProbeVerdict.CONNECTION_FAILED] or
 * [NmeaProbeEnd.READ_FAILED] (log its type; its message can contain the address). When reading failed after data
 * arrived, the [verdict] comes from that data and [end] says the read failed.
 */
public data class NmeaProbeResult(
    val verdict: NmeaProbeVerdict,
    val end: NmeaProbeEnd,
    val counters: NmeaProbeCounters,
    val elapsedMs: Long,
    val failure: Throwable? = null,
) {
    /** The port streams NMEA the registry can read, with or without a position. */
    val reachable: Boolean get() = verdict.reachable
}

/**
 * A one-shot "is there an NMEA receiver on host:port?" test: opens its own short-lived TCP socket (never a live
 * source's), reads for at most [NmeaProbeConfig.observationWindowMs] and classifies the lines with
 * [NmeaProbeClassifier] over the injected [registry] (vendor sentences come from the caller's extra parsers).
 * It stops early on a position or on an explicit no-position GGA/RMC. Never requires a fix or RTK for reachability.
 *
 * Safety:
 * - runs the blocking socket work on [dispatcher] (default [Dispatchers.IO]);
 * - cancelling the calling coroutine closes the socket at once, which ends a blocking connect or read, and the
 *   `CancellationException` is rethrown (it is never reported as a connection failure);
 * - each read is bounded by `SO_TIMEOUT` = min(read timeout, time left in the window), and the window by a monotonic
 *   deadline, so a receiver that accepts and never sends cannot hold the probe longer than the window;
 * - bytes are read in chunks and lines assembled up to [NmeaProbeConfig.maxLineLength]; total input is capped by
 *   [NmeaProbeConfig.maxBytes] / [NmeaProbeConfig.maxLines] (bounded memory on binary or garbage input);
 * - the socket is closed on every path (result, exception, cancellation).
 *
 * Host name resolution happens before the connect timeout applies (pass an IP address to avoid a DNS wait).
 * The probe does not log; the caller logs the result.
 */
public class NmeaTcpProbe internal constructor(
    private val registry: NmeaRegistry,
    private val config: NmeaProbeConfig,
    private val dispatcher: CoroutineDispatcher,
    private val socketFactory: () -> Socket,
) {

    @JvmOverloads
    public constructor(
        registry: NmeaRegistry,
        config: NmeaProbeConfig,
        dispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(registry, config, dispatcher, { Socket() })

    /** Probes [host]:[port]. Throws `IllegalArgumentException` for a blank host or a port outside 1..65535. */
    public suspend fun probe(host: String, port: Int): NmeaProbeResult {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65535) { "port must be in 1..65535" }
        val socket = socketFactory()
        try {
            return coroutineScope {
                // Blocking socket calls ignore coroutine cancellation: close the socket when this probe is cancelled.
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { closeQuietly(socket) }
                }
                try {
                    withContext(dispatcher) { run(socket, host, port) }
                } finally {
                    closer.cancel()
                }
            }
        } finally {
            closeQuietly(socket)
        }
    }

    private suspend fun run(socket: Socket, host: String, port: Int): NmeaProbeResult {
        val startNs = System.nanoTime()
        val classifier = NmeaProbeClassifier(registry)
        fun elapsedMs() = (System.nanoTime() - startNs) / 1_000_000

        val input: InputStream = try {
            runCatching { socket.tcpNoDelay = true }
            runCatching { socket.keepAlive = true }
            socket.connect(InetSocketAddress(host, port), config.connectTimeoutMs)
            socket.getInputStream()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()   // closed by cancellation → CancellationException, not a failure
            return NmeaProbeResult(NmeaProbeVerdict.CONNECTION_FAILED, NmeaProbeEnd.CONNECT_FAILED,
                classifier.counters, elapsedMs(), e)
        }

        val deadlineNs = System.nanoTime() + config.observationWindowMs * 1_000_000
        val buf = ByteArray(BUFFER_SIZE)
        val line = StringBuilder(minOf(config.maxLineLength, 256))
        var lineHasBytes = false
        var lineOverlong = false
        var bytes = 0L
        var linesRead = 0
        var partial = 0
        var failure: Throwable? = null
        var end: NmeaProbeEnd? = null

        fun result(e: NmeaProbeEnd): NmeaProbeResult {
            val counters = classifier.counters.copy(bytes = bytes, partialLines = partial)
            val verdict = if (e == NmeaProbeEnd.READ_FAILED && !classifier.hasEvidence) NmeaProbeVerdict.READ_FAILED
            else classifier.verdict()
            return NmeaProbeResult(verdict, e, counters, elapsedMs(), failure)
        }

        /** Classifies the assembled line; returns an early end when no more reading is needed. */
        fun finishLine(): NmeaProbeEnd? {
            val cls = classifier.offer(line.toString(), truncated = lineOverlong)
            line.setLength(0)
            lineHasBytes = false
            lineOverlong = false
            linesRead++
            return when (cls) {
                NmeaLineClass.POSITION -> NmeaProbeEnd.POSITION_RECEIVED
                NmeaLineClass.EXPLICIT_NO_POSITION -> NmeaProbeEnd.EXPLICIT_NO_POSITION
                else -> null
            }
        }

        reading@ while (true) {
            currentCoroutineContext().ensureActive()
            val remainingNs = deadlineNs - System.nanoTime()
            if (remainingNs <= 0) { end = NmeaProbeEnd.WINDOW_ELAPSED; break }
            if (bytes >= config.maxBytes || linesRead >= config.maxLines) { end = NmeaProbeEnd.LIMIT_REACHED; break }
            val remainingMs = ((remainingNs + 999_999) / 1_000_000).coerceAtLeast(1)
            val n = try {
                socket.soTimeout = minOf(config.readTimeoutMs.toLong(), remainingMs).toInt()
                input.read(buf, 0, minOf(buf.size.toLong(), config.maxBytes - bytes).toInt())
            } catch (_: SocketTimeoutException) {
                continue@reading                     // silence: keep waiting until the window ends
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                failure = e
                end = NmeaProbeEnd.READ_FAILED
                break@reading
            }
            if (n < 0) { end = NmeaProbeEnd.END_OF_STREAM; break }
            bytes += n
            for (i in 0 until n) {
                val b = buf[i].toInt() and 0xFF
                if (b == '\n'.code) {
                    finishLine()?.let { return result(it) }
                    if (linesRead >= config.maxLines) break
                } else {
                    lineHasBytes = true
                    if (line.length < config.maxLineLength) line.append(b.toChar()) else lineOverlong = true
                }
            }
        }
        // What arrived without its newline (cut by EOF, the window, a reset or a limit) is still evidence.
        if (lineHasBytes) {
            partial++
            finishLine()?.let { return result(it) }
        }
        return result(checkNotNull(end))
    }

    private companion object {
        const val BUFFER_SIZE = 4096
        fun closeQuietly(socket: Socket) { runCatching { socket.close() } }
    }
}
