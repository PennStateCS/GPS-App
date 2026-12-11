package app.surrealar.gnss.bluetooth

import android.content.Context
import io.github.pennstatecs.geokit.gnss.bus.adapters.GsvMessage
import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaSource
import io.github.pennstatecs.geokit.gnss.link.LinkLog
import io.github.pennstatecs.geokit.gnss.link.LinkLog.Companion.TAG_NMEA
import io.github.pennstatecs.geokit.gnss.link.LinkLog.Companion.TAG_RECEIVER
import io.github.pennstatecs.geokit.gnss.link.LinkLogLevel
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter
import io.github.pennstatecs.geokit.gnss.log.GnssLog
import io.github.pennstatecs.geokit.gnss.log.NmeaDebugSampler
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.FixProvenance
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * [NmeaSource] that reads NMEA sentences from an external GNSS receiver over **Bluetooth Classic
 * RFCOMM/SPP** (the receiver's "Position streaming → Bluetooth → NMEA" output).
 *
 * This is the Bluetooth sibling of [io.github.pennstatecs.geokit.gnss.link.TcpNmeaSource]: it makes
 * a **single connection attempt** (with a bounded connect retry, see below) and streams until the
 * link drops or [stop] is called. Reconnection with exponential back-off is the responsibility of
 * [ReconnectingNmeaAdapter], which owns the lifecycle of this source — so this class contains **no**
 * reconnect loop of its own and never touches the off-limits connect loop or [NmeaFuser].
 *
 * Android's `BluetoothSocket` cannot live in the pure-JVM geokit-gnss library, so this source lives
 * in the app module (exactly like [app.surrealar.gnss.internal.InternalNmeaSource]). It owns its own
 * [NmeaFuser] and feeds raw lines through the single public seam `NmeaFuser.accept(...)`; sentence
 * parsing and fusion are unchanged.
 *
 * Bluetooth differences from TCP (see docs/development/gnss-transport-architecture.md):
 * - **Connect retry.** The first secure RFCOMM connect is sometimes refused (observed on the RS4
 *   Pro); a bounded retry with back-off recovers it. The standard SPP UUID [DEFAULT_SPP_UUID] is
 *   used with a **secure** socket (no insecure socket / reflection).
 * - **No read timeout.** `BluetoothSocket`'s InputStream has no `soTimeout`; a watchdog closes the
 *   socket after [noDataTimeoutMs] with no bytes, which unblocks the blocked `read()` and lets the
 *   adapter reconnect. A blocked read is also aborted on cancellation by closing the socket.
 *
 * **Cancellable connect (mirrors `TcpNmeaSource`).** Each attempt's socket is published to
 * `activeSocket` **before** the blocking connect, and a cancellation `closer` closes `activeSocket`,
 * so [stop] (which closes it directly) and job cancellation both abort an in-flight connect — not
 * only a blocked read. The per-attempt connect deadline is a structured coroutine child cancelled
 * the instant connect returns (success or failure), so no watchdog outlives its attempt.
 *
 * The one Android dependency — resolving the paired device and opening `BluetoothSocket`s — is
 * behind [RfcommTransport]; the primary constructor takes one (tests inject a fake), and the
 * secondary (context) constructor builds an [AndroidRfcommTransport] for production.
 *
 * (`@OptIn(ExperimentalCoroutinesApi)` for `MutableSharedFlow.resetReplayCache`, as in TcpNmeaSource.)
 *
 * @param transport resolves the saved receiver and opens fresh RFCOMM connections to it.
 * @param onLine called with every NMEA sentence (trimmed, starting with `$`) before it is parsed.
 * @param linkLog where connection lines go; share one instance with the [ReconnectingNmeaAdapter].
 * @param monotonicNowMs host monotonic clock for fixes, before publication.
 * @param onConnectionGeneration synchronous, non-blocking notification before new data, at start and stop.
 * @param onTaggedLine raw line and original reader generation, for connection-scoped associations.
 */
@OptIn(ExperimentalCoroutinesApi::class)
public class BluetoothRfcommNmeaSource(
    private val scope: CoroutineScope,
    private val transport: RfcommTransport,
    registry: NmeaRegistry,
    private val linkLog: LinkLog,
    private val provider: Provider = Provider.EXTERNAL_BT,
    private val onLine: ((String) -> Unit)? = null,
    private val monotonicNowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val onConnectionGeneration: ((Long) -> Unit)? = null,
    private val onTaggedLine: ((String, Long) -> Unit)? = null,
    private val connectAttempts: Int = DEFAULT_CONNECT_ATTEMPTS,
    private val connectBackoffMs: Long = DEFAULT_CONNECT_BACKOFF_MS,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val noDataTimeoutMs: Long = DEFAULT_NO_DATA_TIMEOUT_MS,
) : NmeaSource {

    /**
     * Production constructor: builds an [AndroidRfcommTransport] from [context] for the saved
     * [deviceAddress] on [sppUuid]. Call sites are unchanged from before the [RfcommTransport] seam.
     *
     * @param deviceAddress the paired receiver's Bluetooth address, read once per [prepare]
     *   (null/blank = none configured; the attempt ends at once, logged once per outage).
     */
    public constructor(
        context: Context,
        scope: CoroutineScope,
        deviceAddress: suspend () -> String?,
        registry: NmeaRegistry,
        linkLog: LinkLog,
        provider: Provider = Provider.EXTERNAL_BT,
        sppUuid: UUID = DEFAULT_SPP_UUID,
        onLine: ((String) -> Unit)? = null,
        monotonicNowMs: () -> Long = { System.nanoTime() / 1_000_000L },
        onConnectionGeneration: ((Long) -> Unit)? = null,
        onTaggedLine: ((String, Long) -> Unit)? = null,
        connectAttempts: Int = DEFAULT_CONNECT_ATTEMPTS,
        connectBackoffMs: Long = DEFAULT_CONNECT_BACKOFF_MS,
        connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
        noDataTimeoutMs: Long = DEFAULT_NO_DATA_TIMEOUT_MS,
    ) : this(
        scope = scope,
        transport = AndroidRfcommTransport(context, deviceAddress, sppUuid),
        registry = registry,
        linkLog = linkLog,
        provider = provider,
        onLine = onLine,
        monotonicNowMs = monotonicNowMs,
        onConnectionGeneration = onConnectionGeneration,
        onTaggedLine = onTaggedLine,
        connectAttempts = connectAttempts,
        connectBackoffMs = connectBackoffMs,
        connectTimeoutMs = connectTimeoutMs,
        noDataTimeoutMs = noDataTimeoutMs,
    )

    public companion object {
        private const val TAG = "BtRfcommNmeaSource"
        /** Throttle keys for the connect / retry lines; the adapter resets them on a real connect. */
        private const val RETRY = ReconnectingNmeaAdapter.RETRY_LOG_PREFIX
        /** The well-known Serial Port Profile UUID that Emlid Reach serves NMEA on (hardware-verified). */
        public val DEFAULT_SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        /** Secure RFCOMM connect attempts per connection (the first is sometimes refused on the RS4 Pro). */
        public const val DEFAULT_CONNECT_ATTEMPTS: Int = 3
        /** Back-off between connect attempts, milliseconds. */
        public const val DEFAULT_CONNECT_BACKOFF_MS: Long = 700L
        /** Watchdog cap on a single blocking connect() call, milliseconds. */
        public const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 8_000L
        /**
         * No bytes for this long ⇒ the link is dead (receiver powered off / out of range without
         * closing the socket). The watchdog closes the socket so the adapter's reconnect runs; ≥ a
         * few seconds on a ≥1 Hz stream. Tests shorten it.
         */
        public const val DEFAULT_NO_DATA_TIMEOUT_MS: Long = 10_000L
        /** How often the fuser's GST hold cap (300 ms) is checked while reading. */
        private const val HOLD_TICK_MS = 100L
        /** How often the no-data watchdog polls. */
        private const val WATCHDOG_TICK_MS = 500L
        /** Hard cap on one framed record (far above NMEA 0183's 82 chars; bounds memory on a garbage stream). */
        private const val MAX_RECORD_CHARS = 4096
    }

    private val _fixes = MutableSharedFlow<Fix>(
        replay = 1, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val _gsv = MutableSharedFlow<GsvMessage>(
        replay = 0, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val _rawNmea = MutableSharedFlow<Unit>(
        replay = 0, extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override fun parsedFixes(): SharedFlow<Fix> = _fixes.asSharedFlow()
    override fun gsvStream(): SharedFlow<GsvMessage> = _gsv.asSharedFlow()
    override fun rawNmeaEvents(): SharedFlow<Unit> = _rawNmea.asSharedFlow()
    override fun nmeaTimingStats(): NmeaFuser.FuserTimingStats = fuser.timingStats
    override fun nmeaExtraStats(): NmeaFuser.ExtraSentenceStats = fuser.extraSentenceStats

    // Identical provenance/generation guard to TcpNmeaSource: a fix is published only if the
    // connection that DELIVERED it is still current (not whichever reader or ticker released it),
    // and keeps its original arrival time.
    private val fuser = NmeaFuser(
        provider = provider,
        registry = registry,
        onFix = { fix ->
            val p = fix.provenance
            val gen = p?.connectionGeneration ?: readerGeneration.get()
            if (gen != null && gen == generation) _fixes.tryEmit(
                if (p?.connectionGeneration != null && p.arrivalMonotonicMs != null) fix
                else fix.copy(provenance = (p ?: FixProvenance()).copy(
                    arrivalMonotonicMs = p?.arrivalMonotonicMs ?: monotonicNowMs(), connectionGeneration = gen))
            )
        },
        onGsv = { gsv -> if (readerGeneration.get() == generation) _gsv.tryEmit(gsv) }
    )

    @Volatile private var generation = 0L
    private val readerGeneration = ThreadLocal<Long>()
    private val debugSampler = NmeaDebugSampler("nmea-bt")

    private val lifecycleLock = Any()
    @Volatile private var connectionJob: Job? = null
    /**
     * The socket holder of the CURRENT connection session. Each [start] creates a fresh [SocketOwner]
     * bound to that generation; the connect/read coroutine and its cancellation closer reference
     * **their own** owner, never this shared field — so a stale closer from a superseded session can
     * only ever close its own (already-closed) socket, never a newer session's (the #4 fix).
     */
    @Volatile private var currentOwner: SocketOwner? = null
    override fun isConnectionActive(): Boolean = connectionJob?.isActive == true
    @Volatile private var started = false
    @Volatile private var firstDataLogged = false

    override fun start(): Unit = synchronized(lifecycleLock) {
        if (started || connectionJob?.isActive == true) return
        GnssLog.d(TAG) { "Starting Bluetooth RFCOMM NMEA source (single-connect)" }
        val myGeneration = ++generation
        val owner = SocketOwner(myGeneration)
        currentOwner = owner
        fuser.reset()
        _fixes.resetReplayCache()
        hostCallback("generation") { onConnectionGeneration?.invoke(myGeneration) }
        connectionJob = scope.launch(Dispatchers.IO) {
            try {
                when (val prepared = transport.prepare()) {
                    is Prepared.Unavailable -> {
                        logUnavailable(prepared.reason)
                        return@launch
                    }
                    is Prepared.Ready -> {
                        synchronized(lifecycleLock) {
                            if (myGeneration != generation) return@launch
                            started = true
                            firstDataLogged = false
                        }
                        linkLog.logOnChange(TAG_RECEIVER, RETRY + "connecting", prepared.deviceTag) {
                            "External receiver connecting over Bluetooth RFCOMM"
                        }
                        connectAndRead(prepared.deviceTag, prepared.open, myGeneration, owner)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (!isActive) return@launch
                val logged = linkLog.logOnChange(TAG_RECEIVER, RETRY + "bt.error", "failing", LinkLogLevel.WARN, throwable = e) {
                    "External receiver Bluetooth connect failed (will retry)"
                }
                if (!logged) GnssLog.d(TAG) { "BT connect failed again: ${e.javaClass.simpleName}: ${e.message}" }
                synchronized(lifecycleLock) { if (myGeneration == generation) started = false }
            }
        }
    }

    /** Maps a pre-connect [Prepared.Reason] to its (unchanged) throttle key + diagnostic line. */
    private fun logUnavailable(reason: Prepared.Reason) {
        val (key, message) = when (reason) {
            Prepared.Reason.NO_DEVICE ->
                "nodevice" to "External receiver connect skipped: no Bluetooth device configured"
            Prepared.Reason.NO_PERMISSION ->
                "noperm" to "External receiver Bluetooth connect skipped: BLUETOOTH_CONNECT not granted"
            Prepared.Reason.BT_OFF ->
                "btoff" to "External receiver Bluetooth connect skipped: Bluetooth is off or unavailable"
            Prepared.Reason.BAD_DEVICE ->
                "baddev" to "External receiver Bluetooth connect skipped: address not a valid device"
        }
        linkLog.logOnChange(TAG_RECEIVER, RETRY + key, true, LinkLogLevel.WARN) { message }
    }

    private inline fun hostCallback(kind: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            linkLog.every(TAG_NMEA, "bt.callback.$kind", 60_000L, LinkLogLevel.ERROR, throwable = e) {
                "External receiver host callback ($kind) failed; repeats suppressed for 60 s"
            }
        }
    }

    override fun stop() {
        GnssLog.d(TAG) { "Stopping Bluetooth RFCOMM NMEA source" }
        synchronized(lifecycleLock) {
            generation++
            hostCallback("generation") { onConnectionGeneration?.invoke(generation) }
            started = false
            firstDataLogged = false
            connectionJob?.cancel()
            connectionJob = null
            currentOwner?.close()   // closes THIS session's socket; idempotent, unblocks a blocked connect/read
            currentOwner = null
            fuser.reset()
            _fixes.resetReplayCache()
        }
    }

    /**
     * One blocking connect() with a monotonic deadline implemented by closing the socket; returns the
     * failure (or null on success). The deadline is a **structured coroutine child** cancelled the
     * instant connect() returns — success OR failure — so no watchdog lingers past its attempt and
     * none accumulate across retries. Cancellation of the enclosing coroutine also closes the socket
     * (via the connectAndRead `closer`, which closes `activeSocket` == this [connection]), unblocking
     * the blocking connect() and propagating out as cancellation.
     */
    private suspend fun connectWithTimeout(connection: RfcommConnection): Throwable? = coroutineScope {
        val watchdog = launch {
            delay(connectTimeoutMs)
            runCatching { connection.close() }   // deadline hit: close to unblock the blocking connect()
        }
        try {
            runCatching { connection.connect() }.exceptionOrNull()
        } finally {
            watchdog.cancel()
        }
    }

    private suspend fun connectAndRead(
        deviceTag: String,
        open: () -> RfcommConnection,
        myGeneration: Long,
        owner: SocketOwner,
    ) {
        readerGeneration.set(myGeneration)
        var socket: RfcommConnection? = null
        var closer: Job? = null
        var holdTicker: Job? = null
        var watchdog: Job? = null
        var socketConnected = false
        try {
            // One cancellation closer for the whole connect+read phase. It closes THIS session's
            // [owner] (never a shared field), so a stale closer from a superseded session can only
            // ever close its own socket — never a newer session's (the #4 ownership fix). owner.close()
            // is idempotent and, by closing the socket, unblocks an in-flight connect() or read().
            // Because each attempt's socket is handed to [owner] BEFORE the blocking connect (below),
            // stop()/job cancellation abort an in-flight connect too, not only a blocked read.
            // ATOMIC start: the cleanup body must begin even if the parent is cancelled before this child is
            // dispatched, or a very fast stop()/scope cancellation (seen under load) could cancel it pre-start,
            // skip the finally, and leave the in-flight connect()'s socket (and its blocked thread) unclosed.
            closer = CoroutineScope(coroutineContext).launch(start = CoroutineStart.ATOMIC) {
                try { awaitCancellation() } finally { owner.close() }
            }

            val errors = ArrayList<String>()
            for (i in 1..connectAttempts) {
                synchronized(lifecycleLock) { if (myGeneration != generation) return }
                val attempt = open()
                // Hand the fresh socket to this session's owner BEFORE connecting. adopt() atomically
                // refuses — and immediately closes [attempt] — if the owner was already closed by a
                // concurrent stop()/new start(), so there is no ownership gap between the generation
                // check above and taking ownership (the trap the #4 note warns against).
                if (!owner.adopt(attempt)) return
                val e = connectWithTimeout(attempt)
                if (e == null) { socket = attempt; break }
                // Failed attempt: release it from the owner and close it, then back off and retry fresh.
                owner.release(attempt)
                runCatching { attempt.close() }
                errors += "attempt#$i: ${e.message ?: e.javaClass.simpleName}"
                GnssLog.d(TAG) { "BT secure connect attempt $i failed: ${e.message ?: e.javaClass.simpleName}" }
                if (i < connectAttempts) delay(connectBackoffMs)
            }
            val connectedSocket = socket ?: run {
                linkLog.logOnChange(TAG_RECEIVER, RETRY + "bt.connect", "failing", LinkLogLevel.WARN) {
                    "External receiver Bluetooth RFCOMM connect failed after $connectAttempts attempts (SPP not serving? Flow holding the link?)"
                }
                return
            }
            // [owner] already holds `connectedSocket` (adopted pre-connect); re-check generation (the
            // finally closes the owner, and so the socket, on return).
            synchronized(lifecycleLock) {
                if (myGeneration != generation) return
            }
            socketConnected = true
            linkLog.logOnChange(TAG_RECEIVER, RETRY + "socket", deviceTag) {
                "External receiver Bluetooth RFCOMM socket connected"
            }
            // GST hold cap in time (read() blocks, so it can't rely on the next sentence).
            holdTicker = scope.launch(Dispatchers.IO + readerGeneration.asContextElement(myGeneration)) {
                while (isActive && myGeneration == generation) {
                    delay(HOLD_TICK_MS)
                    synchronized(lifecycleLock) { if (myGeneration == generation) fuser.flushIfStale() }
                }
            }
            // No soTimeout on a BluetoothSocket: a watchdog closes the socket after a data stall so
            // the blocked read() ends and the adapter reconnects.
            val lastRxMs = AtomicLong(monotonicNowMs())
            watchdog = scope.launch(Dispatchers.IO) {
                while (isActive && myGeneration == generation) {
                    delay(WATCHDOG_TICK_MS)
                    if (monotonicNowMs() - lastRxMs.get() >= noDataTimeoutMs) {
                        linkLog.logOnChange(TAG_RECEIVER, RETRY + "deadlink", true, LinkLogLevel.WARN) {
                            "External receiver Bluetooth link dead: no data, reconnecting"
                        }
                        runCatching { connectedSocket.close() }
                        break
                    }
                }
            }

            val input: InputStream = connectedSocket.inputStream()
            val framer = ByteLineFramer(MAX_RECORD_CHARS)
            val buf = ByteArray(4096)
            // Transport-health freshness tiers (see #6). Byte arrival (`lastRxMs`, above) drives the
            // no-data watchdog; a checksum-VALID NMEA sentence (`lastValidNmeaMs`) drives the
            // no-valid-NMEA watchdog here. A continuous stream of framed-but-garbage or bad-checksum
            // $-lines keeps bytes flowing yet never refreshes `lastValidNmeaMs`, so the link is
            // correctly declared dead rather than appearing healthy forever. (The fourth tier — a
            // valid POSITION becoming stale ⇒ not capture-eligible — is decided downstream by the
            // capture/presentation layer, not by the transport source.)
            var lastValidNmeaMs = monotonicNowMs()
            var invalidFrames = 0L
            val invalidStreamLimitMs = noDataTimeoutMs
            while (coroutineContext.isActive) {
                val n = try {
                    input.read(buf)
                } catch (e: Exception) {
                    if (!coroutineContext.isActive) break
                    linkLog.logOnChange(TAG_RECEIVER, RETRY + "remoteclosed", true, LinkLogLevel.WARN) {
                        "External receiver Bluetooth connection closed"
                    }
                    break
                }
                if (n < 0) {
                    linkLog.logOnChange(TAG_RECEIVER, RETRY + "remoteclosed", true, LinkLogLevel.WARN) {
                        "External receiver Bluetooth connection closed by remote"
                    }
                    break
                }
                if (myGeneration != generation) break
                lastRxMs.set(monotonicNowMs())
                framer.offer(buf, n)
                var line = framer.poll()
                while (line != null) {
                    val arrivalMs = monotonicNowMs()
                    if (myGeneration != generation) return
                    val clean = line.trim()
                    // Tier 3 health: ONLY a checksum-VALID sentence proves the link carries real NMEA.
                    // Reuses geokit-gnss's strict framing/checksum check (NmeaFraming) — no second parser.
                    val valid = clean.isNotEmpty() && NmeaFraming.check(clean) == NmeaFrameStatus.VALID
                    if (valid) {
                        lastValidNmeaMs = arrivalMs
                    } else {
                        invalidFrames++
                        if (arrivalMs - lastValidNmeaMs >= invalidStreamLimitMs) {
                            linkLog.logOnChange(TAG_RECEIVER, RETRY + "invalidstream", true, LinkLogLevel.WARN) {
                                "External receiver Bluetooth stream carries no valid NMEA, reconnecting " +
                                    "discarded=${framer.discardedRecords} invalid=$invalidFrames"
                            }
                            return
                        }
                    }
                    // Fusion input is UNCHANGED: every $-prefixed line is still handed to the (off-limits)
                    // fuser exactly as before — the fuser/registry make the authoritative parse decision,
                    // and their checksum policy is deliberately more lenient than NmeaFraming's, so the
                    // health gate above never starves fusion of a line the registry would have accepted.
                    if (clean.isNotEmpty() && clean[0] == '$') {
                        if (!firstDataLogged) {
                            firstDataLogged = true
                            linkLog.i(TAG_RECEIVER, "External receiver first NMEA sentence received over Bluetooth")
                        }
                        try {
                            if (myGeneration == generation) {
                                hostCallback("line") { onLine?.invoke(clean) }
                                if (myGeneration == generation) hostCallback("line") { onTaggedLine?.invoke(clean, myGeneration) }
                            }
                            synchronized(lifecycleLock) {
                                if (myGeneration == generation) {
                                    _rawNmea.tryEmit(Unit)
                                    fuser.accept(clean, arrivalMs, myGeneration)
                                    debugSampler.accept(clean) { "bt:$deviceTag" }
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            linkLog.every(TAG_NMEA, "bt.sentence.error", 60_000L, LinkLogLevel.ERROR, throwable = e) {
                                "External receiver NMEA processing failed: sentence dropped, repeats suppressed for 60 s"
                            }
                        }
                    }
                    line = framer.poll()
                }
            }
        } finally {
            synchronized(lifecycleLock) { if (myGeneration == generation) runCatching { fuser.flush() } }
            watchdog?.cancel()
            holdTicker?.cancel()
            closer?.cancel()
            owner.close()   // releases this session's socket (closes `socket` too); idempotent
            synchronized(lifecycleLock) {
                if (currentOwner === owner) currentOwner = null
                if (myGeneration == generation) started = false
            }
            readerGeneration.remove()
            if (socketConnected) {
                linkLog.logOnChange(TAG_RECEIVER, RETRY + "disconnected", deviceTag) {
                    "External receiver Bluetooth disconnected"
                }
            }
        }
    }

    /**
     * A single connection session's exclusive socket holder (the #4 ownership fix). Each [start]
     * creates one bound to its [generation]; the connect/read coroutine and its cancellation closer
     * reference **this** owner, never a shared field — so a superseded session's delayed cleanup can
     * only ever close its own socket, never a newer session's. All state is guarded by [lock]; [close]
     * is idempotent and, once closed, [adopt] refuses (and immediately closes) any late socket, so
     * there is no window between a generation check and taking ownership in which a socket can leak.
     */
    private class SocketOwner(val generation: Long) {
        private val lock = Any()
        private var socket: RfcommConnection? = null
        private var closed = false

        /**
         * Take ownership of a freshly opened, not-yet-connected [connection]. Returns false — and
         * closes [connection] at once — if this session was already closed by a concurrent
         * stop()/new start(), so the caller must abandon the attempt.
         */
        fun adopt(connection: RfcommConnection): Boolean = synchronized(lock) {
            if (closed) {
                runCatching { connection.close() }
                false
            } else {
                socket = connection
                true
            }
        }

        /** Drop [connection] if it is still the held socket (retiring a failed attempt). */
        fun release(connection: RfcommConnection): Unit = synchronized(lock) {
            if (socket === connection) socket = null
        }

        /** Idempotently close the held socket and refuse further [adopt]s (unblocks a blocked connect/read). */
        fun close(): Unit = synchronized(lock) {
            closed = true
            socket?.let { runCatching { it.close() } }
            socket = null
        }
    }
}

/**
 * Bounded US-ASCII CR/LF line framer over raw byte chunks. LF, CRLF and lone CR all end a record;
 * records longer than [limit] characters are discarded through their terminator and surfaced as ""
 * (counted in [discardedRecords]) so memory is bounded on a garbage stream. App-side equivalent of
 * geokit-gnss's internal `BoundedNmeaLines` (which operates on a Reader and is not visible here).
 */
internal class ByteLineFramer(private val limit: Int = 4096) {
    init { require(limit > 0) }
    private val pending = StringBuilder()
    private val ready = ArrayDeque<String>()
    private var oversized = false
    private var skipLf = false
    var discardedRecords: Long = 0L
        private set

    fun offer(bytes: ByteArray, len: Int) {
        var i = 0
        while (i < len) {
            val c = bytes[i].toInt() and 0xFF
            i++
            if (skipLf) {
                skipLf = false
                if (c == 10) continue
            }
            if (c == 13 || c == 10) {
                skipLf = c == 13
                ready.addLast(finish())
                continue
            }
            if (!oversized) {
                if (pending.length == limit) {
                    pending.setLength(0)
                    oversized = true
                } else pending.append(c.toChar())
            }
        }
    }

    fun poll(): String? = ready.removeFirstOrNull()

    private fun finish(): String {
        if (oversized) discardedRecords++
        val line = if (oversized) "" else pending.toString()
        pending.setLength(0)
        oversized = false
        return line
    }
}
