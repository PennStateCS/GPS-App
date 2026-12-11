package app.surrealar.ui.settings.receiver

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.receiver.selection.ConnectError
import app.surrealar.receiver.selection.ConnectionAttempt
import app.surrealar.receiver.selection.ProfileMismatch
import app.surrealar.receiver.selection.ReceiverSelectionState
import app.surrealar.receiver.selection.ReceiverTarget
import app.surrealar.settings.model.ProfileOrigin
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.SkySnapshot
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverBattery
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverCapabilities

/** Where a value on the receiver screens comes from (shown as a tag next to it). */
enum class ValueOrigin {
    /** The connected receiver reported it (Emlid device info, verified for the saved host). */
    REPORTED,
    /** The user chose or entered it. */
    SET_BY_USER,
    /** The app's default (nobody chose it). */
    DEFAULT,
    /** The profile was set from a receiver report earlier, but the receiver is not confirming it now. */
    EARLIER_REPORT,
    /** Not known. */
    UNKNOWN,
}

/** The connection state chip on the receiver card. */
sealed interface CardConnection {
    /** Tablet (device) GNSS is the source. */
    data object DeviceGnss : CardConnection
    /** Test before switch: probing a receiver (nothing saved yet). */
    data object Testing : CardConnection
    data object Connecting : CardConnection
    data object Connected : CardConnection
    data object Reconnecting : CardConnection
    /** External selected and the adapter is active, but its link is down (disconnected / error). */
    data object Unavailable : CardConnection
    /**
     * External selected and a receiver is saved, but no connection is running for it (before the first connect, or the
     * saved receiver is not the active source): it is only the selection, not proof of a working receiver.
     */
    data object Selected : CardConnection
    /** The test for the saved receiver failed. */
    data class Failed(val error: ConnectError) : CardConnection
}

/**
 * A test / switch shown as its own line under the chips (M3): the chip keeps showing the active link (and the fix and
 * satellite chips the live receiver) while another receiver is tested.
 */
sealed interface CardAttempt {
    val target: ReceiverTarget
    /** "Testing 192.168.…" */
    data class Testing(override val target: ReceiverTarget) : CardAttempt
    /** "Connecting to 192.168.…" (the test passed; saving and activating). */
    data class Connecting(override val target: ReceiverTarget) : CardAttempt
    /**
     * The test of [target] failed. [keepsCurrent] = the active source keeps streaming ("still using …"); false = the
     * current source is not streaming either.
     */
    data class Failed(override val target: ReceiverTarget, val error: ConnectError, val keepsCurrent: Boolean) : CardAttempt
}

/** Fix quality shown on the card. */
enum class CardFix { NO_FIX, SINGLE, DGPS, FLOAT, FIX, DEAD_RECKONING }

/**
 * Everything the receiver card shows, from the selection core plus live GNSS. Pure: strings are resolved by
 * [ReceiverCardBinder].
 */
data class ReceiverCardModel(
    val external: Boolean,
    /** Receiver display name (reported name, saved name or host); null for tablet GNSS or nothing saved. */
    val receiverName: String?,
    /** host:port of the saved receiver (null when none). */
    val target: ReceiverTarget?,
    /** Model/profile label and where it comes from (null for tablet GNSS). */
    val modelLabel: String?,
    val modelOrigin: ValueOrigin?,
    val connection: CardConnection,
    /** Connected AND a live position from that receiver is arriving ("Connected and streaming"). */
    val streaming: Boolean = false,
    /** Fix quality and satellites; null when no live position from the selected source. */
    val fix: CardFix?,
    val satsUsed: Int?,
    val satsVisible: Int?,
    /** Battery percent, only when the receiver reports a battery. */
    val batteryPercent: Int?,
    val batteryCharging: Boolean,
    val mismatch: ProfileMismatch?,
    /**
     * Bluetooth only: a receiver is saved but its model has not been confirmed for this device, so the shown model and
     * antenna offset are not vouched for (Bluetooth can't self-identify). The card shows a "set the model" warning.
     */
    val btModelUnconfirmed: Boolean = false,
    /** A test, switch or failed switch of a receiver that is not the chip's state (null: none). */
    val attemptLine: CardAttempt?,
    /** Retry is offered when the saved receiver is not streaming. */
    val canRetry: Boolean,
    val busy: Boolean,
    /** The receiver selection could not be saved (e.g. the switch to tablet GNSS): shown on the card. */
    val selectionSaveError: String? = null,
) {
    /** A failed switch to ANOTHER receiver (the chip shows the current source): shown as an inline note. */
    val failedSwitch: CardAttempt.Failed? get() = attemptLine as? CardAttempt.Failed
}

/** Builds [ReceiverCardModel] (pure, unit-tested). */
object ReceiverCardPresenter {

    fun present(
        s: ReceiverSelectionState,
        fix: Fix?,
        sky: SkySnapshot?,
        battery: ReceiverBattery?,
        capabilities: ReceiverCapabilities,
    ): ReceiverCardModel {
        val external = s.selectedSource == LocationSourceType.EXTERNAL
        // Bluetooth is a separate, probe-less transport: its card has no TCP host/port, no HTTP identity/mismatch and
        // no test-before-switch attempt line. (TCP is the default connType, so the TCP path below is unchanged.)
        if (external && s.connType == ExternalConnectionType.BT) return presentBluetooth(s, fix, sky, battery, capabilities)
        val connection = connection(s, external)
        val streaming = connection == CardConnection.DeviceGnss || connection == CardConnection.Connected ||
            connection == CardConnection.Reconnecting
        // The fix shown must come from the selected source and transport (a stale device-GNSS fix, a replay fix, or a
        // fix from the other transport never shows as this receiver's). This path is TCP or device (Bluetooth is routed
        // to presentBluetooth above), so external here means EXTERNAL_TCP exactly.
        val liveFix = fix?.takeIf { f ->
            streaming && validLatLon(f) && f.provider == (if (external) Provider.EXTERNAL_TCP else Provider.INTERNAL)
        }
        val used = sky?.takeIf { liveFix != null && it.totalVisible > 0 }?.totalUsed ?: liveFix?.satsUsed
        val visible = sky?.takeIf { liveFix != null && it.totalVisible > 0 }?.totalVisible ?: liveFix?.satsVisible ?: used
        val identity = s.identity
        val (modelLabel, modelOrigin) = when {
            !external -> null to null
            identity != null && identity.modelVerified ->
                (identity.recognizedProfile?.label ?: identity.reportedModel ?: s.profile.label) to ValueOrigin.REPORTED
            else -> s.profile.label to when (s.profileOrigin) {
                ProfileOrigin.USER -> ValueOrigin.SET_BY_USER
                ProfileOrigin.DEFAULT -> ValueOrigin.DEFAULT
                ProfileOrigin.RECEIVER -> ValueOrigin.EARLIER_REPORT
            }
        }
        val name = if (!external) null else
            identity?.name?.takeIf { it.isNotBlank() } ?: s.savedName ?: s.savedTarget?.host
        val showBattery = external && capabilities.hasBattery && battery != null &&
            s.activeProvider == ProviderChoice.EXTERNAL_TCP
        return ReceiverCardModel(
            external = external,
            receiverName = name,
            target = if (external) s.savedTarget else null,
            modelLabel = modelLabel,
            modelOrigin = modelOrigin,
            connection = connection,
            streaming = connection == CardConnection.Connected && liveFix != null,
            fix = liveFix?.let { fixOf(it.rtkStatus) },
            satsUsed = if (liveFix != null) used else null,
            satsVisible = if (liveFix != null) visible else null,
            batteryPercent = if (showBattery) battery!!.percent else null,
            batteryCharging = showBattery && battery!!.isCharging,
            mismatch = if (external) s.mismatch else null,
            attemptLine = attemptLine(s, external, connection, streaming),
            canRetry = external && s.savedTarget != null && !s.busy &&
                (connection == CardConnection.Unavailable || connection == CardConnection.Selected ||
                    connection is CardConnection.Failed),
            busy = s.busy,
            selectionSaveError = s.selectionSaveError,
        )
    }

    /**
     * The receiver card for the Bluetooth transport. The connection state comes from the Bluetooth adapter's REAL
     * link state ([ReceiverSelectionState.btLink]), never merely from "EXTERNAL_BT is the selected provider": Connected
     * only when the Bluetooth link is actually CONNECTED, Connecting during a first connect, Reconnecting while an
     * active link is re-establishing itself, Selected when a device is saved but Bluetooth is not active, Unavailable
     * when the active link is down or errored (and when nothing is saved). "Streaming" additionally requires a valid
     * external position. No HTTP identity/mismatch and no probe attempt line apply.
     */
    private fun presentBluetooth(
        s: ReceiverSelectionState,
        fix: Fix?,
        sky: SkySnapshot?,
        battery: ReceiverBattery?,
        capabilities: ReceiverCapabilities,
    ): ReceiverCardModel {
        val active = s.activeProvider == ProviderChoice.EXTERNAL_BT
        val connected = active && s.btLink == ConnectionState.CONNECTED
        val liveFix = fix?.takeIf { f -> connected && validLatLon(f) && f.provider == Provider.EXTERNAL_BT }
        val connection = btConnection(s)
        val used = sky?.takeIf { liveFix != null && it.totalVisible > 0 }?.totalUsed ?: liveFix?.satsUsed
        val visible = sky?.takeIf { liveFix != null && it.totalVisible > 0 }?.totalVisible ?: liveFix?.satsVisible ?: used
        // Bluetooth can't self-identify: the model is trusted only when the user confirmed it for THIS device
        // (remembered by MAC). Otherwise it is unconfirmed — the card warns and the antenna offset is not vouched for.
        val confirmed = s.btModelConfirmed
        val modelOrigin = if (confirmed) ValueOrigin.SET_BY_USER else ValueOrigin.UNKNOWN
        val showBattery = active && capabilities.hasBattery && battery != null
        return ReceiverCardModel(
            external = true,
            receiverName = s.savedBtName ?: s.savedBtAddress,
            target = null,
            modelLabel = s.profile.label,
            modelOrigin = modelOrigin,
            connection = connection,
            streaming = connection == CardConnection.Connected && liveFix != null,
            fix = liveFix?.let { fixOf(it.rtkStatus) },
            satsUsed = if (liveFix != null) used else null,
            satsVisible = if (liveFix != null) visible else null,
            batteryPercent = if (showBattery) battery!!.percent else null,
            batteryCharging = showBattery && battery!!.isCharging,
            mismatch = null,
            btModelUnconfirmed = s.btModelUnconfirmed,
            attemptLine = null,
            canRetry = s.savedBtAddress != null && !s.busy && connection != CardConnection.Connected,
            busy = s.busy,
            selectionSaveError = s.selectionSaveError,
        )
    }

    /**
     * The connection chip state, Bluetooth-aware: the real Bluetooth link when the saved transport is Bluetooth,
     * otherwise the TCP-oriented [connection]. Use this anywhere outside [present] that needs the link state for either
     * transport (e.g. the receiver details page), so a streaming Bluetooth link is never shown as "Selected, not
     * connected" just because the TCP-only path does not understand it.
     */
    fun connectionFor(s: ReceiverSelectionState): CardConnection {
        val external = s.selectedSource == LocationSourceType.EXTERNAL
        return if (external && s.connType == ExternalConnectionType.BT) btConnection(s) else connection(s, external)
    }

    /** The Bluetooth adapter's link state as a chip (shared by [present]'s Bluetooth path and [connectionFor]). */
    fun btConnection(s: ReceiverSelectionState): CardConnection {
        // Mirror the picker's row status ([ReceiverPickerRows.btStatus]) and the TCP card path ([activeLink]) so a
        // Bluetooth receiver reads the same state on the card, the details page and the picker: Selected when it is
        // the saved receiver but Bluetooth is not the active provider, otherwise the Bluetooth adapter's REAL link
        // state. An automatic reconnect is its own Reconnecting state (never collapsed into a first-connect
        // "Connecting"), and a down or errored active link is Unavailable, never a misleading "Connecting".
        if (s.activeProvider != ProviderChoice.EXTERNAL_BT) {
            return if (s.savedBtAddress != null) CardConnection.Selected else CardConnection.Unavailable
        }
        return when (s.btLink) {
            ConnectionState.CONNECTED -> CardConnection.Connected
            ConnectionState.CONNECTING -> CardConnection.Connecting
            ConnectionState.RECONNECTING -> CardConnection.Reconnecting
            else -> CardConnection.Unavailable
        }
    }

    /**
     * The chip state: the ACTIVE link (device GNSS, or the external link). A test / switch is the chip state only
     * when it is for the saved receiver (or none is saved) and that receiver is not streaming (Retry, the automatic
     * reconnect, a first connect); a test of ANOTHER receiver is shown by [attemptLine] instead.
     */
    fun connection(s: ReceiverSelectionState, external: Boolean = s.selectedSource == LocationSourceType.EXTERNAL): CardConnection {
        val active = activeLink(s, external)
        if (external && attemptOwnsChip(s, active)) {
            when (s.attempt) {
                is ConnectionAttempt.Testing -> return CardConnection.Testing
                is ConnectionAttempt.Switching -> return CardConnection.Connecting
                else -> Unit
            }
        }
        return active
    }

    /** What is actually streaming (or why not), ignoring a test in progress. */
    fun activeLink(s: ReceiverSelectionState, external: Boolean = s.selectedSource == LocationSourceType.EXTERNAL): CardConnection {
        if (!external) return CardConnection.DeviceGnss
        val failed = s.attempt as? ConnectionAttempt.Failed
        if (s.activeProvider != ProviderChoice.EXTERNAL_TCP) {
            return when {
                failed != null && (s.savedTarget == null || failed.target == s.savedTarget) -> CardConnection.Failed(failed.error)
                s.savedTarget != null -> CardConnection.Selected
                else -> CardConnection.Unavailable
            }
        }
        return when (s.link) {
            ConnectionState.CONNECTED -> CardConnection.Connected
            ConnectionState.CONNECTING -> CardConnection.Connecting
            ConnectionState.RECONNECTING -> CardConnection.Reconnecting
            else -> CardConnection.Unavailable
        }
    }

    private fun attemptTarget(a: ConnectionAttempt): ReceiverTarget? = when (a) {
        is ConnectionAttempt.Testing -> a.target
        is ConnectionAttempt.Switching -> a.target
        else -> null
    }

    private fun isStreaming(c: CardConnection) =
        c == CardConnection.DeviceGnss || c == CardConnection.Connected || c == CardConnection.Reconnecting

    private fun attemptOwnsChip(s: ReceiverSelectionState, active: CardConnection): Boolean {
        val target = attemptTarget(s.attempt) ?: return false
        return !isStreaming(active) && (s.savedTarget == null || target == s.savedTarget)
    }

    /** The separate attempt line (M3), or null when the attempt is the chip state or there is none. */
    private fun attemptLine(s: ReceiverSelectionState, external: Boolean, connection: CardConnection, streaming: Boolean): CardAttempt? {
        val ownsChip = external && attemptOwnsChip(s, activeLink(s, external))
        return when (val a = s.attempt) {
            is ConnectionAttempt.Testing -> if (ownsChip) null else CardAttempt.Testing(a.target)
            is ConnectionAttempt.Switching -> if (ownsChip) null else CardAttempt.Connecting(a.target)
            is ConnectionAttempt.Failed ->
                if (connection is CardConnection.Failed) null else CardAttempt.Failed(a.target, a.error, keepsCurrent = streaming)
            else -> null
        }
    }

    fun fixOf(status: RtkStatus): CardFix = when (status) {
        RtkStatus.FIX -> CardFix.FIX
        RtkStatus.FLOAT -> CardFix.FLOAT
        RtkStatus.DGPS -> CardFix.DGPS
        RtkStatus.SINGLE -> CardFix.SINGLE
        RtkStatus.DEAD_RECKONING -> CardFix.DEAD_RECKONING
        else -> CardFix.NO_FIX
    }

    /** Fix liveness = a valid lat/lon (never wall-clock age against the GNSS timestamp). */
    private fun validLatLon(f: Fix): Boolean {
        val lat = f.latDeg
        val lon = f.lonDeg
        return !lat.isNaN() && !lon.isNaN() && lat in -90.0..90.0 && lon in -180.0..180.0 && !(lat == 0.0 && lon == 0.0)
    }
}
