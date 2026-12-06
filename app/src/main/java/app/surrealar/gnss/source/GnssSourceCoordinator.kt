package app.surrealar.gnss.source

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.repository.SettingsRepository
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.util.DiagnosticsLogger
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Centralizes **live provider activation** for the GNSS subsystem.
 *
 * ### Selected source vs active provider
 * - **Selected source** = the user's persisted choice (`SettingsRepository.locationSource`,
 *   `LocationSourceType` Internal/External/Simulator). Owned by [SettingsRepository] / DataStore.
 * - **Active provider** = what is actually streaming fixes right now
 *   ([SourceSettings.activeProvider], `ProviderChoice` INTERNAL / EXTERNAL_TCP / EXTERNAL_BT / REPLAY).
 *   The only mutator is [SourceSettings.setActiveProvider]; this coordinator is the single place that
 *   calls it.
 *
 * ### What this coordinator owns
 * Flipping the **active provider** (and emitting the diagnostic transition logs). When it activates
 * EXTERNAL_TCP, `FixSwitchboard` binds the external adapter, which opens the TCP NMEA connection,
 * waits for first data, and retries with backoff — that adapter is the connection validator, so the
 * coordinator does not duplicate any probe. No stale/wrong-provider data can surface while it
 * connects: the internal adapter is not bound while External is active and `currentFix` stays null
 * until the receiver streams, so the toolbar shows a clean waiting state.
 *
 * ### What this coordinator does NOT do (yet)
 * It does **not** persist the selected source, disable mock-location publishing, validate the
 * receiver, or touch any UI state. Those remain in `SettingsFragment` (and DataStore). The
 * `activate…Provider` method names reflect this: they ONLY change the active provider. Do not rename
 * them back to full-switch verbs (`switchTo…`, `connect…`) unless they actually perform the full
 * sequence below.
 *
 * ### External TCP activation order (must be preserved by callers)
 * 1. save connection type (`setExternalConnType`)
 * 2. save host/port (`setExternalTcp`)
 * 3. save selected source = External (`setLocationSource`)
 * 4. validate the receiver if required (probe / let the adapter connect)
 * 5. **activate** the External TCP provider ([activateExternalTcpProvider]) — only after 1–4
 *
 * [restoreSavedSourceOnStartup] is the one method that orchestrates a small read-decide-activate
 * flow; the `activate…Provider` methods are pure one-line provider flips.
 */
/** Lets the coordinator force the external receiver connection to re-read the saved host/port. */
interface ExternalReconnectable {
    fun reconnectNow(reason: String)
}

@Singleton
class GnssSourceCoordinator @Inject constructor(
    private val sourceSettings: SourceSettings,
    private val settingsRepository: SettingsRepository,
    private val externalReconnect: ExternalReconnectable,
    // Default lets direct (test) callers omit it; Hilt always injects the @ExternalBtAdapter binding
    // via the full constructor, so production uses the Bluetooth adapter's reconnectable.
    @app.surrealar.di.ExternalBtAdapter private val externalBtReconnect: ExternalReconnectable = externalReconnect,
) {
    /** host:port the external provider was last activated for (null = not activated this process). */
    @Volatile var activeExternalTarget: Pair<String, Int>? = null
        private set

    /** Bluetooth address the external provider was last activated for (null = not activated this process). */
    @Volatile var activeExternalBtAddress: String? = null
        private set

    /** Serializes the check-and-flip of the active provider so the selection-revision guard is atomic. */
    private val activationLock = Any()

    /**
     * Selection revision: bumped by every operator-initiated source activation (the public
     * `activate…Provider` methods). [restoreSavedSourceOnStartup] snapshots it before reading
     * settings and, under [activationLock], refuses to activate when it has changed — so a source the
     * operator chose during the (async, sub-second) startup window is never overridden by the stale
     * restore decision. This is the "selection revision" ownership mechanism #5 asks for: the newest
     * selection always wins, and the check-and-flip is atomic, so there is no window between the guard
     * and the provider flip in which a concurrent selection can be clobbered.
     */
    @Volatile private var selectionEpoch = 0L

    /**
     * Called once per process at app launch. Restores the live provider from the persisted selected
     * source WITHOUT requiring the user to open Settings or rotate the device. For a saved External
     * receiver it honours the saved transport: a Bluetooth receiver re-activates EXTERNAL_BT (its
     * adapter reconnects to the paired device) and a TCP receiver re-activates EXTERNAL_TCP; in
     * neither case does it fall back to the other transport. If the transport's config is missing
     * (no saved host/port, or no saved BT address), or the user switched away during the startup
     * window, it stays/returns to Internal rather than silently substituting the device GNSS.
     */
    suspend fun restoreSavedSourceOnStartup() {
        val epoch = selectionEpoch   // selection-revision snapshot: the newest operator choice wins
        val selected = readOr("selected source", LocationSourceType.INTERNAL) { settingsRepository.locationSource.first() }
        val active = sourceSettings.activeProvider.value
        DiagnosticsLogger.i("GNSS", "GNSS source restore started selectedSource=$selected activeProvider=$active")

        val connType = readOr("external transport", ExternalConnectionType.DEFAULT) { settingsRepository.externalConnType.first() }
        val host = readOr<String?>("external host", null) { settingsRepository.externalTcpHost.first() }
        val port = readOr<Int?>("external port", null) { settingsRepository.externalTcpPort.first() }
        val btAddress = readOr<String?>("external bt address", null) { settingsRepository.externalBtAddress.first() }
        val decision = SourceRoutingDecisions.resolveStartupProvider(selected, connType, host, port, btAddress)

        if (decision.provider == ProviderChoice.INTERNAL) {
            // External selected but not usable → keep Internal and record the mismatch reason so the
            // diagnostic export can explain the selected=EXTERNAL/active=INTERNAL state. (For Internal/
            // Simulator selections there is no mismatch — just the safe default.)
            if (selected == LocationSourceType.EXTERNAL) {
                val mismatch = SourceRoutingDecisions.classifySelectedActiveMismatch(
                    selected, ProviderChoice.INTERNAL,
                    externalConfigured = SourceRoutingDecisions.externalConfigUsableFor(connType, host, port, btAddress)
                )
                DiagnosticsLogger.w("GNSS",
                    "GNSS source restore kept Device GNSS: external receiver not restored selected=EXTERNAL " +
                        "active=INTERNAL transport=$connType reason=${mismatch.reason}")
            }
            synchronized(activationLock) {
                if (selectionEpoch != epoch) { logRestoreSuperseded(); return }
                activateInternalLocked(reason = decision.reason)
            }
            return
        }

        // The "Startup selectedSource=…" line above already has the sources; just the decision here.
        DiagnosticsLogger.i("GNSS", "GNSS source restore reconnecting saved external receiver transport=$connType")

        // Coherent re-read immediately before activation. If the persisted selection, transport OR
        // endpoint changed during the (async, sub-second) startup window — the operator switched
        // source, switched BT⇄TCP, or picked a different receiver — then the first decision is stale.
        // Together with the [selectionEpoch] guard below (which catches an operator activation that
        // left the persisted config unchanged), restore defers entirely: it never overrides a newer
        // selection, never activates a stale TCP endpoint over a BT receiver, and never the reverse.
        val freshSelected = readOr("selected source (re-check)", LocationSourceType.INTERNAL) { settingsRepository.locationSource.first() }
        val freshConnType = readOr("external transport (re-check)", ExternalConnectionType.DEFAULT) { settingsRepository.externalConnType.first() }
        val freshHost = readOr<String?>("external host (re-check)", null) { settingsRepository.externalTcpHost.first() }
        val freshPort = readOr<Int?>("external port (re-check)", null) { settingsRepository.externalTcpPort.first() }
        val freshBt = readOr<String?>("external bt address (re-check)", null) { settingsRepository.externalBtAddress.first() }
        val freshDecision = SourceRoutingDecisions.resolveStartupProvider(freshSelected, freshConnType, freshHost, freshPort, freshBt)
        // The resolution reason, not the endpoint, is what StartupResolution carries, so compare the
        // endpoint explicitly too: a receiver swap on the same transport must also abort the restore.
        val endpointChanged = when (decision.provider) {
            ProviderChoice.EXTERNAL_BT  -> freshBt != btAddress
            ProviderChoice.EXTERNAL_TCP -> freshHost != host || freshPort != port
            else -> true
        }

        synchronized(activationLock) {
            if (selectionEpoch != epoch || freshDecision.provider != decision.provider || endpointChanged) {
                logRestoreSuperseded()
                return
            }
            when (decision.provider) {
                // Non-null: decision == EXTERNAL_BT implies externalBtConfigUsable(btAddress) was true.
                ProviderChoice.EXTERNAL_BT -> activateExternalBtLocked(btAddress!!, reason = decision.reason)
                // Non-null: decision == EXTERNAL_TCP implies externalConfigUsable(host, port) was true.
                else -> activateExternalTcpLocked(host!!, port!!, reason = decision.reason)
            }
        }
    }

    private fun logRestoreSuperseded() {
        DiagnosticsLogger.i("GNSS", "GNSS source restore aborted: source changed before activation (newer selection wins)")
    }

    /** A DataStore read with a logged fallback (never a silent one); cancellation is rethrown. */
    private suspend fun <T> readOr(what: String, default: T, read: suspend () -> T): T =
        try {
            read()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagnosticsLogger.w("GNSS", "GNSS source restore setting read failed: using default setting=\"$what\" default=${default ?: "none"}", e)
            default
        }

    /**
     * Makes Internal the **active provider** (`setActiveProvider(INTERNAL)`) and logs the reason.
     * Does NOT persist the selected source or disable mock publishing — callers own that.
     */
    fun activateInternalProvider(reason: String): Unit = synchronized(activationLock) {
        selectionEpoch++   // operator-initiated: later wins over an in-flight startup restore
        activateInternalLocked(reason)
    }

    private fun activateInternalLocked(reason: String) {
        // The switch itself is logged once at I by GnssFeedTracker ("Source A → B"); this is detail.
        DiagnosticsLogger.d("GNSS") { "GNSS source set to Device GNSS reason=\"$reason\"" }
        sourceSettings.setActiveProvider(ProviderChoice.INTERNAL)
    }

    /**
     * Switches the active provider to NMEA replay and returns the provider that was active, so
     * [endReplay] can restore it. Not persisted: a restart comes back to the saved source.
     */
    fun startReplay(reason: String): ProviderChoice {
        val previous = sourceSettings.activeProvider.value
        DiagnosticsLogger.i("GNSS", "NMEA replay source activated previous=$previous reason=\"$reason\"")
        sourceSettings.setActiveProvider(ProviderChoice.REPLAY)
        return previous
    }

    /** Ends replay by restoring [previous] (never REPLAY itself; falls back to Internal). */
    fun endReplay(previous: ProviderChoice, reason: String) {
        val restore = if (previous == ProviderChoice.REPLAY) ProviderChoice.INTERNAL else previous
        DiagnosticsLogger.i("GNSS", "NMEA replay source ended REPLAY → $restore reason=\"$reason\"")
        if (sourceSettings.activeProvider.value == ProviderChoice.REPLAY) sourceSettings.setActiveProvider(restore)
    }

    /**
     * Receiver selection "Reconnect" of the receiver that is already the active External TCP target: makes the
     * external adapter reconnect now (re-activating the same target deliberately never drops a live stream). A no-op
     * unless External TCP is the active provider.
     */
    fun reconnectExternalTcpProvider(reason: String) {
        if (sourceSettings.activeProvider.value != ProviderChoice.EXTERNAL_TCP) return
        DiagnosticsLogger.d("RECEIVER") { "External receiver reconnect requested reason=\"$reason\"" }
        externalReconnect.reconnectNow(reason)
    }

    /**
     * Makes External TCP the **active provider** (`setActiveProvider(EXTERNAL_TCP)`) and logs the
     * reason. [host]/[port] are for diagnostics only — the actual connection params are read by
     * `TcpNmeaSource` from [SettingsRepository], which the caller must have already persisted (see
     * the External TCP activation order in the class KDoc). Connection validation/retry is delegated
     * to the external adapter the switchboard binds.
     */
    fun activateExternalTcpProvider(host: String, port: Int, reason: String): Unit = synchronized(activationLock) {
        selectionEpoch++   // operator-initiated: later wins over an in-flight startup restore
        activateExternalTcpLocked(host, port, reason)
    }

    private fun activateExternalTcpLocked(host: String, port: Int, reason: String) {
        DiagnosticsLogger.d("RECEIVER") { "External receiver source activation requested host=$host port=$port reason=\"$reason\"" }
        val target = host to port
        if (sourceSettings.activeProvider.value == ProviderChoice.EXTERNAL_TCP) {
            // Already External: setting the same provider is a no-op for the switchboard, so the
            // existing socket would keep streaming from the PREVIOUS host/port. Reconnect so the
            // newly saved receiver takes effect — but only when the target actually changed, so
            // re-validating the same receiver (e.g. reopening Settings) never drops a live stream.
            if (target != activeExternalTarget) {
                activeExternalTarget = target
                externalReconnect.reconnectNow("receiver changed to $host:$port")
            }
            return
        }
        activeExternalTarget = target
        sourceSettings.setActiveProvider(ProviderChoice.EXTERNAL_TCP)
        DiagnosticsLogger.d("GNSS") { "External receiver source activated provider=EXTERNAL_TCP reason=\"$reason\"" }
    }

    /**
     * Makes External Bluetooth the **active provider** (`setActiveProvider(EXTERNAL_BT)`) and logs the
     * reason. [address] is the paired receiver's Bluetooth address — the actual connection params are
     * read by `BluetoothRfcommNmeaSource` from [SettingsRepository], which the caller must have already
     * persisted (`setExternalBt`). Connection validation/retry is delegated to the BT external adapter
     * the switchboard binds. Mirrors [activateExternalTcpProvider]: re-activating the same address while
     * already on Bluetooth reconnects only when the address changed, so re-validating never drops a stream.
     */
    fun activateExternalBtProvider(address: String, reason: String): Unit = synchronized(activationLock) {
        selectionEpoch++   // operator-initiated: later wins over an in-flight startup restore
        activateExternalBtLocked(address, reason)
    }

    private fun activateExternalBtLocked(address: String, reason: String) {
        DiagnosticsLogger.d("RECEIVER") { "External receiver Bluetooth source activation requested reason=\"$reason\"" }
        if (sourceSettings.activeProvider.value == ProviderChoice.EXTERNAL_BT) {
            if (address != activeExternalBtAddress) {
                activeExternalBtAddress = address
                externalBtReconnect.reconnectNow("receiver changed (bluetooth)")
            }
            return
        }
        activeExternalBtAddress = address
        sourceSettings.setActiveProvider(ProviderChoice.EXTERNAL_BT)
        DiagnosticsLogger.d("GNSS") { "External receiver source activated provider=EXTERNAL_BT reason=\"$reason\"" }
    }

    /** Receiver selection "Reconnect" for the active Bluetooth receiver; a no-op unless EXTERNAL_BT is active. */
    fun reconnectExternalBtProvider(reason: String) {
        if (sourceSettings.activeProvider.value != ProviderChoice.EXTERNAL_BT) return
        DiagnosticsLogger.d("RECEIVER") { "External receiver Bluetooth reconnect requested reason=\"$reason\"" }
        externalBtReconnect.reconnectNow(reason)
    }
}
