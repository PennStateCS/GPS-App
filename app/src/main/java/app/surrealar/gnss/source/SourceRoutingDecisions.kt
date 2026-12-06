package app.surrealar.gnss.source

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.SourceSettings.ProviderChoice

/**
 * Pure, side-effect-free decisions for GNSS source routing.
 *
 * Extracted from [GnssSourceCoordinator] so the selected-source-vs-active-provider logic is unit
 * testable in isolation from DataStore, adapters, and Android. The coordinator uses these for
 * startup activation; the same [classifySelectedActiveMismatch] reasons describe the
 * `selected=EXTERNAL active=INTERNAL` state seen in diagnostics.
 *
 * No I/O, no clock, no logging.
 */
object SourceRoutingDecisions {

    /** External TCP config is usable only with a non-blank host AND a non-null port. */
    fun externalConfigUsable(host: String?, port: Int?): Boolean =
        !host.isNullOrBlank() && port != null

    /** External Bluetooth config is usable only with a non-blank paired-device address. */
    fun externalBtConfigUsable(address: String?): Boolean =
        !address.isNullOrBlank()

    /** True when the saved external transport's config can actually be used to connect. */
    fun externalConfigUsableFor(
        connType: ExternalConnectionType,
        host: String?,
        port: Int?,
        btAddress: String?,
    ): Boolean = when (connType) {
        ExternalConnectionType.BT -> externalBtConfigUsable(btAddress)
        else -> externalConfigUsable(host, port)
    }

    /** Which provider to activate at startup, plus the diagnostic reason. */
    data class StartupResolution(val provider: ProviderChoice, val reason: String)

    /**
     * Pure decision behind `restoreSavedSourceOnStartup`: given the persisted selection, the saved
     * external transport and its config, decide which provider to make active. External is only
     * resolved when the config for its transport is usable; otherwise the safe Internal default is
     * kept (the app never pretends External is active when it cannot be, and never silently
     * substitutes the internal GNSS for an unconfigured external receiver).
     *
     * The transport is honoured: a saved Bluetooth receiver resolves to [ProviderChoice.EXTERNAL_BT]
     * (never to a stale TCP endpoint) and a saved TCP receiver resolves to
     * [ProviderChoice.EXTERNAL_TCP].
     */
    fun resolveStartupProvider(
        selected: LocationSourceType,
        connType: ExternalConnectionType,
        host: String?,
        port: Int?,
        btAddress: String?,
    ): StartupResolution =
        when {
            selected != LocationSourceType.EXTERNAL ->
                StartupResolution(ProviderChoice.INTERNAL, "startup-restore-internal")
            connType == ExternalConnectionType.BT ->
                if (externalBtConfigUsable(btAddress))
                    StartupResolution(ProviderChoice.EXTERNAL_BT, "startup-restore-bt")
                else
                    StartupResolution(ProviderChoice.INTERNAL, "startup-restore-no-bt-address")
            !externalConfigUsable(host, port) ->
                StartupResolution(ProviderChoice.INTERNAL, "startup-restore-no-host")
            else ->
                StartupResolution(ProviderChoice.EXTERNAL_TCP, "startup-restore")
        }

    enum class MismatchKind { NONE, EXTERNAL_SELECTED_INTERNAL_ACTIVE, INTERNAL_SELECTED_EXTERNAL_ACTIVE }

    /** A selected-vs-active divergence with a short, greppable reason (reason is null when aligned). */
    data class Mismatch(val kind: MismatchKind, val reason: String?) {
        val isMismatch: Boolean get() = kind != MismatchKind.NONE
    }

    /**
     * Classifies whether the user's [selected] source and the live [active] provider diverge, and
     * why. [externalConfigured] distinguishes "External selected but never configured" from
     * "configured but not yet streaming / unavailable".
     */
    fun classifySelectedActiveMismatch(
        selected: LocationSourceType,
        active: ProviderChoice,
        externalConfigured: Boolean
    ): Mismatch = when {
        selected == LocationSourceType.EXTERNAL && active == ProviderChoice.INTERNAL ->
            Mismatch(
                MismatchKind.EXTERNAL_SELECTED_INTERNAL_ACTIVE,
                if (externalConfigured) "external_unavailable_or_connecting" else "external_not_configured"
            )
        selected != LocationSourceType.EXTERNAL &&
            (active == ProviderChoice.EXTERNAL_TCP || active == ProviderChoice.EXTERNAL_BT) ->
            Mismatch(
                MismatchKind.INTERNAL_SELECTED_EXTERNAL_ACTIVE,
                "active_external_while_${selected.name.lowercase()}_selected"
            )
        else -> Mismatch(MismatchKind.NONE, null)
    }
}
