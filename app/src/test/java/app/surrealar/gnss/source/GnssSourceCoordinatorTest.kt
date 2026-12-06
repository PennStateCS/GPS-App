package app.surrealar.gnss.source

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.repository.SettingsRepository
import io.github.pennstatecs.geokit.gnss.capture.GnssCaptureSettings
import app.surrealar.gnss.settings.GnssReceiverSettings
import app.surrealar.settings.model.AppearanceSettings
import app.surrealar.settings.model.ArDisplaySettings
import app.surrealar.settings.model.CoordinateDisplaySettings
import app.surrealar.settings.model.DeveloperSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.gnss.source.ConnectionProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [GnssSourceCoordinator]. These guard the saved-External cold-start path (the bug
 * where the toolbar showed RS2+ but live data didn't restore until rotation) and confirm the
 * `activate…Provider` methods are provider-activation only — they do NOT persist settings.
 *
 * Robolectric is used only so `android.util.Log` (hit by the coordinator's diagnostic logs) works;
 * the coordinator logic under test is pure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GnssSourceCoordinatorTest {

    /** Fake that records writes so tests can assert the coordinator does NOT persist anything. */
    private class FakeSettingsRepository(
        source: LocationSourceType,
        host: String?,
        port: Int?,
        connType: ExternalConnectionType = ExternalConnectionType.TCP,
        btAddress: String? = null,
    ) : SettingsRepository {
        var setLocationSourceCalls = 0
        var setExternalTcpCalls = 0
        var setMockLocationCalls = 0

        override val locationSource: Flow<LocationSourceType> = flowOf(source)
        override val externalTcpHost: Flow<String?> = flowOf(host)
        override val externalTcpPort: Flow<Int?> = flowOf(port)
        override val externalConnType: Flow<ExternalConnectionType> = flowOf(connType)
        override val externalBtAddress: Flow<String?> = flowOf(btAddress)

        // Unused by the coordinator — empty flows / no-op setters.
        override val externalTcpName: Flow<String?> = emptyFlow()
        override val externalReceiverProfile: Flow<app.surrealar.settings.model.ExternalReceiverProfile> = emptyFlow()
        override val externalReceiverSettings: Flow<app.surrealar.settings.model.ExternalReceiverSettings> = emptyFlow()
        override val gnssCaptureSettings: Flow<GnssCaptureSettings> = emptyFlow()
        override val arDisplaySettings: Flow<ArDisplaySettings> = emptyFlow()
        override val coordinateDisplaySettings: Flow<CoordinateDisplaySettings> = emptyFlow()
        override val mockLocationEnabled: Flow<Boolean> = emptyFlow()
        override val arVisibilityMode: Flow<String> = emptyFlow()
        override val arVisibilityCustomized: Flow<Boolean> = emptyFlow()
        override val arVisibleIds: Flow<Set<String>> = emptyFlow()
        override val gnssReceiverSettings: Flow<GnssReceiverSettings> = emptyFlow()
        override val developerSettings: Flow<DeveloperSettings> = emptyFlow()
        override val appearanceSettings: Flow<AppearanceSettings> = emptyFlow()
        override val stakeoutSettings: Flow<app.surrealar.settings.model.StakeoutSettings> = emptyFlow()
        override val mapSettings: Flow<app.surrealar.ui.rendermap.MapSettings> = emptyFlow()

        override suspend fun setExternalReceiverProfile(profile: app.surrealar.settings.model.ExternalReceiverProfile) {}
        override suspend fun setExternalReceiverSettings(settings: app.surrealar.settings.model.ExternalReceiverSettings) {}
        override suspend fun setLocationSource(v: LocationSourceType) { setLocationSourceCalls++ }
        override suspend fun setExternalTcp(host: String, port: Int, name: String) { setExternalTcpCalls++ }
        override suspend fun setMockLocationEnabled(enabled: Boolean) { setMockLocationCalls++ }
        override suspend fun setArVisibilityMode(mode: String) {}
        override suspend fun setArVisibilityCustomized(customized: Boolean) {}
        override suspend fun setArVisibleIds(ids: Set<String>) {}
        override suspend fun setExternalConnType(v: ExternalConnectionType) {}
        override suspend fun clearExternalTcp() {}
        override suspend fun setGnssCaptureSettings(settings: GnssCaptureSettings) {}
        override suspend fun setArDisplaySettings(settings: ArDisplaySettings) {}
        override suspend fun setCoordinateDisplaySettings(settings: CoordinateDisplaySettings) {}
        override suspend fun setGnssReceiverSettings(settings: GnssReceiverSettings) {}
        override suspend fun setDeveloperSettings(settings: DeveloperSettings) {}
        override suspend fun setAppearanceSettings(settings: AppearanceSettings) {}
        override suspend fun setStakeoutSettings(settings: app.surrealar.settings.model.StakeoutSettings) {}
        override suspend fun setMapSettings(settings: app.surrealar.ui.rendermap.MapSettings) {}
    }

    private fun sourceSettings(initial: ProviderChoice) = SourceSettings(
        _activeProvider = MutableStateFlow(initial),
        connectionProfiles = MutableStateFlow<List<ConnectionProfile>>(emptyList()),
        activeProfileId = MutableStateFlow<String?>(null)
    )

    private fun coordinator(
        source: LocationSourceType = LocationSourceType.INTERNAL,
        host: String? = null,
        port: Int? = null,
        connType: ExternalConnectionType = ExternalConnectionType.TCP,
        btAddress: String? = null,
        initialProvider: ProviderChoice = ProviderChoice.INTERNAL
    ): Pair<GnssSourceCoordinator, Pair<SourceSettings, FakeSettingsRepository>> {
        val ss = sourceSettings(initialProvider)
        val repo = FakeSettingsRepository(source, host, port, connType, btAddress)
        return GnssSourceCoordinator(ss, repo, object : ExternalReconnectable { override fun reconnectNow(reason: String) {} }) to (ss to repo)
    }

    // ── Receiver change while External is already active ─────────────────────────

    @Test fun `changing receiver while external is active reconnects only when host or port differ`() {
        val reconnects = mutableListOf<String>()
        val ss = sourceSettings(ProviderChoice.INTERNAL)
        val c = GnssSourceCoordinator(ss, FakeSettingsRepository(LocationSourceType.EXTERNAL, null, null),
            object : ExternalReconnectable { override fun reconnectNow(reason: String) { reconnects += reason } })

        c.activateExternalTcpProvider("192.168.42.1", 9001, "first")   // provider switch, no reconnect
        assertEquals(0, reconnects.size)
        c.activateExternalTcpProvider("192.168.42.1", 9001, "revalidate") // same receiver: keep stream
        assertEquals(0, reconnects.size)
        c.activateExternalTcpProvider("192.168.42.7", 9001, "new receiver")
        assertEquals(1, reconnects.size)
        c.activateExternalTcpProvider("192.168.42.7", 9002, "new port")
        assertEquals(2, reconnects.size)
        assertEquals(ProviderChoice.EXTERNAL_TCP, ss.activeProvider.value)
    }

    // ── Task 3: provider activation methods ──────────────────────────────────────

    @Test fun `activateInternalProvider sets INTERNAL and persists nothing`() {
        val (c, deps) = coordinator(initialProvider = ProviderChoice.EXTERNAL_TCP)
        val (ss, repo) = deps
        c.activateInternalProvider("test")
        assertEquals(ProviderChoice.INTERNAL, ss.activeProvider.value)
        assertEquals(0, repo.setLocationSourceCalls)
        assertEquals(0, repo.setExternalTcpCalls)
        assertEquals(0, repo.setMockLocationCalls)
    }

    @Test fun `activateExternalTcpProvider sets EXTERNAL_TCP and persists nothing`() {
        val (c, deps) = coordinator(initialProvider = ProviderChoice.INTERNAL)
        val (ss, repo) = deps
        c.activateExternalTcpProvider("192.168.2.174", 9001, "test")
        assertEquals(ProviderChoice.EXTERNAL_TCP, ss.activeProvider.value)
        assertEquals("does not persist host/port", 0, repo.setExternalTcpCalls)
        assertEquals("does not persist selected source", 0, repo.setLocationSourceCalls)
    }

    // ── Task 4: startup restore ──────────────────────────────────────────────────

    @Test fun `restore - saved Internal activates Internal`() = runBlocking {
        val (c, deps) = coordinator(source = LocationSourceType.INTERNAL, initialProvider = ProviderChoice.EXTERNAL_TCP)
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }

    @Test fun `restore - saved External with host activates External`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, host = "192.168.2.174", port = 9001,
            initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_TCP, deps.first.activeProvider.value)
        // restore must not persist — it only activates the live provider
        assertEquals(0, deps.second.setLocationSourceCalls)
        assertEquals(0, deps.second.setExternalTcpCalls)
    }

    @Test fun `restore - saved External with no host stays Internal`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, host = null, port = null,
            initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }

    @Test fun `restore - saved External with blank host stays Internal`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, host = "   ", port = 9001,
            initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }

    @Test fun `restore - saved External with null port stays Internal`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, host = "192.168.2.174", port = null,
            initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }

    // ── Bluetooth cold-start restore (P0: a saved BT receiver must come back, not fall to Internal) ──

    @Test fun `restore - saved External Bluetooth with an address activates External BT`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, connType = ExternalConnectionType.BT,
            btAddress = "AA:BB:CC:DD:EE:FF", initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_BT, deps.first.activeProvider.value)
        assertEquals("AA:BB:CC:DD:EE:FF", c.activeExternalBtAddress)
        // restore only activates the live provider — it must not persist
        assertEquals(0, deps.second.setLocationSourceCalls)
        assertEquals(0, deps.second.setExternalTcpCalls)
    }

    @Test fun `restore - saved External Bluetooth never resurrects a stale TCP endpoint`() = runBlocking {
        // Transport is BT with an address, but a stale TCP host/port is also present from an earlier
        // TCP receiver. Restore must honour BT and must NOT activate the old TCP endpoint.
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, host = "10.9.9.9", port = 9001,
            connType = ExternalConnectionType.BT, btAddress = "AA:BB:CC:DD:EE:FF",
            initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_BT, deps.first.activeProvider.value)
        assertEquals(null, c.activeExternalTarget)   // the TCP target was never touched
    }

    @Test fun `restore - saved External Bluetooth with no address stays Internal`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, connType = ExternalConnectionType.BT,
            btAddress = null, initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }

    @Test fun `restore - saved External Bluetooth with blank address stays Internal`() = runBlocking {
        val (c, deps) = coordinator(
            source = LocationSourceType.EXTERNAL, connType = ExternalConnectionType.BT,
            btAddress = "   ", initialProvider = ProviderChoice.INTERNAL
        )
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, deps.first.activeProvider.value)
    }
}
