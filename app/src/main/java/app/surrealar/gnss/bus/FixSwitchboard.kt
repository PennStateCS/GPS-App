package app.surrealar.gnss.bus

import io.github.pennstatecs.geokit.gnss.bus.adapters.RawNmeaProvider
import io.github.pennstatecs.geokit.gnss.bus.adapters.SkyProvider
import io.github.pennstatecs.geokit.gnss.bus.adapters.SourceAdapter
import io.github.pennstatecs.geokit.gnss.bus.adapters.Startable
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.SkySnapshot
import app.surrealar.gnss.source.SourceSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.util.DiagnosticsLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Routes GNSS fixes and sky snapshots from the currently selected source.
 *
 * The rest of the app should collect from this switchboard instead of talking
 * directly to internal GNSS, TCP, Bluetooth, or any other source adapter. When
 * the active provider changes, the switchboard stops the current adapter, starts
 * the new adapter, and republishes its streams through the shared buses.
 *
 * To add another provider, add a new ProviderChoice, implement SourceAdapter,
 * and include it in the adapters map.
 */
class FixSwitchboard(
    private val scope: CoroutineScope,
    private val sourceSettings: SourceSettings,
    private val adapters: Map<ProviderChoice, SourceAdapter>,
    /** No fix for this long ⇒ [currentFix] is cleared (the position is no longer live). */
    private val fixStaleAfterMs: Long = DEFAULT_FIX_STALE_MS,
    private val monotonicNowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    /**
     * Applied to every fix before it is published (datum normalisation; see geokit-gnss FixDatumNormalizer).
     * If it throws, the fix is dropped and the live position withdrawn (fail closed; see onTransformFailed).
     */
    private val fixTransform: (Fix) -> Fix = { it },
) : FixBus, SkyBus {

    companion object {
        const val DEFAULT_FIX_STALE_MS = 10_000L
        private const val LIVENESS_CHECK_MS = 1_000L
    }

    private val EmptySky = SkySnapshot(
        satellites = emptyList(),
        epoch = Instant.EPOCH,
        source = io.github.pennstatecs.geokit.gnss.model.SkySource.UNKNOWN,
        smoothWindowMs = null
    )

    /*
     * Keep the most recent fix available for late collectors. The extra buffer
     * gives short UI stalls some breathing room without blocking the GNSS source.
     */
    private val _fixes = MutableSharedFlow<Fix>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val fixes: SharedFlow<Fix> = _fixes.asSharedFlow()

    private val _sky = MutableStateFlow(EmptySky)
    override val sky: StateFlow<SkySnapshot> = _sky.asStateFlow()

    /*
     * Nullable snapshot of the most recent fix from the CURRENTLY bound provider.
     *
     * Unlike [fixes] (a replay=1 SharedFlow that holds its last value until a new one
     * arrives), this is reset to null the instant a provider switch begins. UI code that
     * needs a guaranteed "current provider only, no stale carry-over" view of the live fix
     * should read this instead of the replay buffer: after a switch it reads null until the
     * new provider actually emits, so the toolbar/map/capture never show the old source's fix.
     */
    private val _currentFix = MutableStateFlow<Fix?>(null)
    val currentFix: StateFlow<Fix?> = _currentFix.asStateFlow()

    private val publicationRate=FixPublicationRate()
    private var rateConnectionGeneration:Long?=null
    private val _publishedFixHz=MutableStateFlow<Double?>(null)
    /** Successfully normalized/published observations per second, after source conflation. */
    val publishedFixHz:StateFlow<Double?> = _publishedFixHz.asStateFlow()

    private fun resetPublicationRate(){publicationRate.reset();_publishedFixHz.value=null;rateConnectionGeneration=null}

    /** Emits once for every raw NMEA sentence from the active external adapter. */
    private val _rawNmea = MutableSharedFlow<Unit>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val rawNmea: SharedFlow<Unit> = _rawNmea.asSharedFlow()

    private var providerCollectJob: Job? = null
    private var currentFixCollector: Job? = null
    private var skyJob: Job? = null
    private var rawNmeaJob: Job? = null
    private var livenessJob: Job? = null
    @Volatile private var currentAdapter: SourceAdapter? = null
    private val lifecycleLock = Any()
    private var watcherGeneration = 0L

    // Debug-build fix-rate accounting (see GnssDebugLog). Collector coroutine only.
    private var debugFixesInWindow = 0
    private var debugWindowStartMs = 0L

    /** Monotonic receive time (ms) of the last fix from the bound provider; 0 = none yet. */
    @Volatile private var lastFixReceivedAtMs = 0L

    /**
     * True while [currentFix] was cleared because the bound provider stopped producing fixes (signal
     * lost, receiver disconnected, GGA quality 0) or its fixes cannot be transformed (fail closed). Liveness is judged by RECEIVE time on a monotonic
     * clock — never by the fix's GNSS timestamp vs. the device clock, which can be skewed.
     */
    private val _fixStale = MutableStateFlow(false)
    val fixStale: StateFlow<Boolean> = _fixStale.asStateFlow()

    /*
     * Monotonic token bumped on every rebind. Each fix collector captures the generation it
     * was launched under and drops any emission once the token has advanced. This is a
     * belt-and-suspenders guard on top of job cancellation: coroutine cancellation is
     * cooperative, so a just-stopped old-provider collector could otherwise slip one late
     * emission into currentFix after the switch. The generation check makes that impossible.
     */
    @Volatile private var bindGeneration = 0

    /**
     * Serialises "check generation, then publish" against a rebind's "bump generation, then clear". The datum
     * transform runs between a collector's first check and its publish (on a multi-threaded dispatcher), so the
     * first check alone cannot stop a superseded fix from landing after the clear.
     */
    private val publishLock = Any()

    /** Fixes dropped in a row because [fixTransform] threw (collector coroutine only); reset on success / rebind. */
    private var consecutiveTransformFailures = 0

    /**
     * Fail-closed handling of a fix whose [fixTransform] threw (e.g. datum normalisation failed).
     *
     * The fix is dropped: it never reaches [fixes] or [currentFix], so the map, AR, mock location and capture
     * cannot see an un-normalised position presented as normalised (and ReceiverFeedDatum records no datum for
     * it). The last good position is withdrawn IMMEDIATELY (first failure, not after N): [currentFix] → null,
     * the replay buffer is cleared and [fixStale] goes true, exactly as when the provider goes silent. Pages
     * therefore show "waiting for position" (liveness = a valid lat/lon present, which is now absent) instead
     * of a frozen earlier fix while the receiver keeps sending positions that cannot be used. A failed fix
     * does not count as "received" for the liveness clock; the next fix that transforms successfully clears
     * [fixStale] and publishes normally. Logged once in full, then at most once a minute (no coordinates).
     */
    private fun onTransformFailed(adapter: SourceAdapter, fix: Fix, e: Throwable) {
        consecutiveTransformFailures++
        resetPublicationRate()
        DiagnosticsLogger.every("GNSS", "switchboard.transform", 60_000L, 'E', throwable = e) {
            "GNSS fix transform failed: fix dropped, no live position published " +
                "adapter=${adapter::class.simpleName} provider=${fix.provider} droppedInARow=$consecutiveTransformFailures"
        }
        if (_currentFix.value != null || !_fixStale.value) {
            _currentFix.value = null
            _fixes.resetReplayCache()
            _fixStale.value = true
            app.surrealar.gnss.debug.GnssDebugLog.event("switchboard") {
                "TRANSFORM FAILED: fix dropped from ${adapter::class.simpleName} — currentFix cleared"
            }
        }
    }

    /** Wall-clock time of the most recent provider transition (0 = none yet). For diagnostics. */
    @Volatile var lastProviderSwitchAtMs: Long = 0L
        private set

    /**
     * Starts watching the selected provider and binds to the matching adapter.
     *
     * This is expected to be called once during app startup. Calling it again while it is
     * running is a no-op (after [stop] it starts fresh).
     */
    fun start() = synchronized(lifecycleLock) {
        // Idempotent: restarting the watcher while it runs could interleave two rebinds (a cancelled
        // collector still inside rebindTo while the new one enters), orphaning jobs.
        if (providerCollectJob?.isActive == true) return
        app.surrealar.util.DevLog.d("FixSwitchboard") { "Starting switchboard" }

        val watcher = ++watcherGeneration
        providerCollectJob = scope.launch {
            var previousChoice: ProviderChoice? = null
            sourceSettings.activeProvider.collect { choice ->
                synchronized(lifecycleLock) {
                if (watcher != watcherGeneration) return@synchronized
                if (previousChoice != null && previousChoice != choice) {
                    lastProviderSwitchAtMs = System.currentTimeMillis()
                    // The switch itself is logged once at I by GnssFeedTracker ("Source A → B").
                    DiagnosticsLogger.d("GNSS") { "GNSS source rebound $previousChoice → $choice: current fix and sky cleared" }
                }
                previousChoice = choice

                val adapter = adapters[choice]
                if (adapter == null) {
                    DiagnosticsLogger.e("GNSS", "GNSS source bind failed: no adapter registered, stream will be empty source=$choice")
                    rebindTo(null)
                } else {
                    bind(adapter)
                }
                }
            }
        }
    }

    /**
     * Nudges the currently-bound source to retry a start that was blocked waiting for a runtime
     * permission (e.g. INTERNAL started before location permission was granted at cold launch).
     * Safe to call repeatedly — it is a no-op when the source is already active or not waiting, so
     * it never creates duplicate listeners. Called on app resume and when permission is granted.
     */
    fun retryActiveSourceIfStalled(reason: String) {
        (currentAdapter as? PermissionRetryable)?.retryIfAwaitingPermission(reason)
    }

    /**
     * Stops provider observation and disconnects from the active adapter.
     */
    fun stop() = synchronized(lifecycleLock) {
        app.surrealar.util.DevLog.d("FixSwitchboard") { "Stopping switchboard" }

        ++watcherGeneration
        providerCollectJob?.cancel()
        providerCollectJob = null

        rebindTo(null)
    }

    private fun bind(adapter: SourceAdapter) {
        if (currentAdapter === adapter) return
        rebindTo(adapter)
    }

    private fun rebindTo(next: SourceAdapter?) {
        app.surrealar.util.DevLog.d("FixSwitchboard") {
            "Rebinding source: ${currentAdapter?.let { it::class.simpleName }} -> ${next?.let { it::class.simpleName }}"
        }

        /*
         * Stop collectors before stopping the adapter. That prevents old source
         * emissions from leaking through while the provider switch is in progress.
         */
        currentFixCollector?.cancel()
        currentFixCollector = null

        skyJob?.cancel()
        skyJob = null

        rawNmeaJob?.cancel()
        rawNmeaJob = null

        livenessJob?.cancel()
        livenessJob = null
        // Invalidate publication before stopping a potentially slow outgoing adapter.
        val generation = synchronized(publishLock) {
            val g = ++bindGeneration
            lastFixReceivedAtMs = 0L
            resetPublicationRate()
            _fixStale.value = false
            _currentFix.value = null
            _fixes.resetReplayCache()
            _sky.value = EmptySky
            consecutiveTransformFailures = 0
            g
        }
        (currentAdapter as? Startable)?.stop()
        currentAdapter = next

        debugFixesInWindow = 0
        debugWindowStartMs = monotonicNowMs()
        consecutiveTransformFailures = 0
        app.surrealar.gnss.debug.GnssDebugLog.event("switchboard") {
            "rebind → ${next?.let { it::class.simpleName } ?: "none"} (generation=$generation); current fix and sky cleared"
        }

        if (next == null) {
            return
        }

        (next as? Startable)?.start()

        currentFixCollector = scope.launch {
            /*
             * Only the latest fix matters for the live UI. Conflation prevents slow
             * collectors from building a backlog during high-rate GNSS updates.
             */
            next.fixes.conflate().collect { fix ->
                // Drop emissions from a superseded binding (see bindGeneration).
                if (generation != bindGeneration) return@collect
                // Datum normalisation (NAD83(2011) receiver output → WGS84) before anyone sees it.
                // Fail closed: a fix whose transform throws is never published (see onTransformFailed).
                val out = try {
                    fixTransform(fix)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    // Errors too (e.g. a class-init failure): fail closed instead of ending this collector.
                    // A collector superseded while inside the transform must not touch the new binding's state.
                    synchronized(publishLock) {
                        if (generation == bindGeneration) onTransformFailed(next, fix, t)
                    }
                    return@collect
                }
                synchronized(publishLock) {
                if (generation != bindGeneration) return@synchronized
                if (consecutiveTransformFailures > 0) {
                    // Throttled like the failure side: intermittent failures must not log a line per epoch.
                    DiagnosticsLogger.every("GNSS", "switchboard.transform.recovered", 60_000L) {
                        "GNSS fix transform recovered: publishing fixes again " +
                            "adapter=${next::class.simpleName} droppedFixes=$consecutiveTransformFailures"
                    }
                    consecutiveTransformFailures = 0
                }
                val now = monotonicNowMs()
                if (app.surrealar.gnss.debug.GnssDebugLog.enabled) {
                    debugFixesInWindow++
                    app.surrealar.gnss.debug.GnssDebugLog.every("switchboard.rate", "switchboard") {
                        val windowS = ((now - debugWindowStartMs).coerceAtLeast(1)) / 1000.0
                        val rate = debugFixesInWindow / windowS
                        debugFixesInWindow = 0; debugWindowStartMs = now
                        "bound=${next::class.simpleName} fix rate=${"%.1f".format(rate)}/s " +
                            "last: ${fix.provider} ${fix.rtkStatus} sats=${fix.satsUsed}/${fix.satsVisible} " +
                            "hAcc=${fix.hAccM} gnssTime=${fix.timeUtc} gap=${if (lastFixReceivedAtMs == 0L) "-" else "${now - lastFixReceivedAtMs}ms"}"
                    }
                }
                val connectionGeneration=out.provenance?.connectionGeneration
                if(connectionGeneration!=rateConnectionGeneration) {
                    resetPublicationRate()
                    rateConnectionGeneration=connectionGeneration
                }
                publicationRate.record(now)?.let { _publishedFixHz.value=it }
                lastFixReceivedAtMs = now
                if (_fixStale.value) {
                    _fixStale.value = false
                    DiagnosticsLogger.every("GNSS", "switchboard.fixes.resumed", 60_000L) {
                        "GNSS fixes resumed adapter=${next::class.simpleName}"
                    }
                }
                // Re-check after the transform, atomically with the publish (see publishLock). tryEmit never fails
                // here: the buffer drops oldest, so it is what emit did without suspending.
                _currentFix.value = out
                _fixes.tryEmit(out)
                }
            }
        }

        livenessJob = scope.launch {
            while (true) {
                delay(LIVENESS_CHECK_MS)
                if (generation != bindGeneration) break
                val last = lastFixReceivedAtMs
                if (last == 0L || _fixStale.value) continue
                if (monotonicNowMs() - last > fixStaleAfterMs) {
                    // Stop presenting the last position as live. Pages watching currentFix show
                    // "waiting"; late subscribers to fixes don't get the frozen fix replayed.
                    synchronized(publishLock) {
                        if (generation == bindGeneration && lastFixReceivedAtMs == last && !_fixStale.value &&
                            monotonicNowMs() - last > fixStaleAfterMs) {
                            _fixStale.value = true
                            resetPublicationRate()
                            _currentFix.value = null
                            _fixes.resetReplayCache()
                        }
                    }
                    app.surrealar.gnss.debug.GnssDebugLog.event("switchboard") {
                        "STALE: no fix for ${monotonicNowMs() - last} ms from ${next::class.simpleName} — currentFix cleared"
                    }
                    DiagnosticsLogger.w("GNSS", "GNSS fixes stopped: current fix cleared " +
                        "adapter=${next::class.simpleName} silentMs=$fixStaleAfterMs")
                }
            }
        }

        val skyFlow = (next as? SkyProvider)?.sky
        skyJob = if (skyFlow != null) {
            scope.launch {
                skyFlow.collect { snapshot ->
                    synchronized(publishLock) { if (generation == bindGeneration) _sky.value = snapshot }
                }
            }
        } else {
            _sky.value = EmptySky
            null
        }

        rawNmeaJob = (next as? RawNmeaProvider)?.let { provider ->
            scope.launch { provider.rawNmea.collect {
                synchronized(publishLock) { if (generation == bindGeneration) _rawNmea.tryEmit(Unit) }
            } }
        }
    }
}

/**
 * Optional contract for a source/adapter whose [Startable.start] can be blocked waiting for a
 * runtime permission, and which can re-attempt once permission is available. Implementations must
 * make [retryIfAwaitingPermission] a no-op when already active (so retries never double-register).
 */
interface PermissionRetryable {
    fun retryIfAwaitingPermission(reason: String)
}