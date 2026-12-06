package app.surrealar.gnss.source

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.repository.SettingsRepository
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plain-JVM (no Robolectric) tests for [GnssSourceCoordinator]: startup restore for every saved
 * source, read failures, the abort when the source changes mid-restore, replay start/end, and the
 * "reconnect only when the external target changed" rule (no double start of the same receiver).
 */
class GnssSourceCoordinatorJvmTest {

    private val providerFlow = MutableStateFlow(ProviderChoice.INTERNAL)
    private val sourceSettings = SourceSettings(providerFlow, MutableStateFlow(emptyList()), MutableStateFlow(null))
    private val reconnects = mutableListOf<String>()
    private val reconnect = object : ExternalReconnectable {
        override fun reconnectNow(reason: String) { reconnects += reason }
    }

    private fun repo(
        source: Flow<LocationSourceType> = flowOf(LocationSourceType.INTERNAL),
        host: Flow<String?> = flowOf(null),
        port: Flow<Int?> = flowOf(null),
        connType: Flow<ExternalConnectionType> = flowOf(ExternalConnectionType.TCP),
        btAddress: Flow<String?> = flowOf(null),
    ): SettingsRepository = Mockito.mock(SettingsRepository::class.java).also {
        Mockito.`when`(it.locationSource).thenReturn(source)
        Mockito.`when`(it.externalTcpHost).thenReturn(host)
        Mockito.`when`(it.externalTcpPort).thenReturn(port)
        Mockito.`when`(it.externalConnType).thenReturn(connType)
        Mockito.`when`(it.externalBtAddress).thenReturn(btAddress)
    }

    private fun coordinator(repo: SettingsRepository = repo()) = GnssSourceCoordinator(sourceSettings, repo, reconnect)

    private fun failing(): Flow<Nothing> = flow { throw java.io.IOException("datastore") }

    // ── restore ──────────────────────────────────────────────────────────────

    @Test fun restore_savedInternal_activatesInternal() = runBlocking {
        providerFlow.value = ProviderChoice.EXTERNAL_TCP
        coordinator().restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_savedSimulator_activatesInternal() = runBlocking {
        coordinator(repo(source = flowOf(LocationSourceType.SIMULATOR), host = flowOf("h"), port = flowOf(9000)))
            .restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_savedExternalWithTarget_activatesExternal() = runBlocking {
        coordinator(repo(source = flowOf(LocationSourceType.EXTERNAL), host = flowOf("192.168.42.1"), port = flowOf(9001)))
            .restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        assertTrue(reconnects.isEmpty())
    }

    @Test fun restore_savedExternalWithoutHost_staysInternal() = runBlocking {
        coordinator(repo(source = flowOf(LocationSourceType.EXTERNAL), host = flowOf(null), port = flowOf(9001)))
            .restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_savedExternalBluetoothWithAddress_activatesExternalBt() = runBlocking {
        val c = coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = flowOf(ExternalConnectionType.BT),
            btAddress = flowOf("AA:BB:CC:DD:EE:FF"),
        ))
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_BT, providerFlow.value)
        assertEquals("AA:BB:CC:DD:EE:FF", c.activeExternalBtAddress)
        assertTrue(reconnects.isEmpty())
    }

    @Test fun restore_savedExternalBluetoothWithoutAddress_staysInternal() = runBlocking {
        coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = flowOf(ExternalConnectionType.BT),
            btAddress = flowOf(null),
            // a stale TCP endpoint is present but must never be resurrected for a BT selection
            host = flowOf("10.9.9.9"), port = flowOf(9001),
        )).restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_hostAndPortReadFailures_fallBackToInternal() = runBlocking {
        coordinator(repo(source = flowOf(LocationSourceType.EXTERNAL), host = failing(), port = failing()))
            .restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_sourceReadFailure_defaultsToInternal() = runBlocking {
        providerFlow.value = ProviderChoice.EXTERNAL_TCP
        coordinator(repo(source = failing(), host = flowOf("h"), port = flowOf(9000))).restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun restore_sourceChangedBeforeActivation_aborts() = runBlocking {
        var reads = 0
        val source = flow {
            emit(if (reads++ == 0) LocationSourceType.EXTERNAL else LocationSourceType.INTERNAL)
        }
        coordinator(repo(source = source, host = flowOf("h"), port = flowOf(9000))).restoreSavedSourceOnStartup()
        assertEquals("restore must not override a switch made during startup", ProviderChoice.INTERNAL, providerFlow.value)
        assertEquals(2, reads)
    }

    @Test fun restore_recheckReadFailure_aborts() = runBlocking {
        var reads = 0
        val source = flow {
            if (reads++ > 0) throw java.io.IOException("re-check")
            emit(LocationSourceType.EXTERNAL)
        }
        coordinator(repo(source = source, host = flowOf("h"), port = flowOf(9000))).restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    // ── #5 / #33: startup restore cannot override a newer selection ────────────

    /** A flow emitting [first] on its first collection and [second] on every later collection. */
    private fun <T> switching(first: T, second: T): Flow<T> {
        val n = AtomicInteger(0)
        return flow { emit(if (n.getAndIncrement() == 0) first else second) }
    }

    @Test fun restore_savedTcpWithStaleBtAddress_activatesTcpNotBt() = runBlocking {
        // TCP transport with a usable host/port; a stale BT address from an earlier receiver is also
        // present. Restore must honour TCP and never activate the stale BT receiver.
        val c = coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = flowOf(ExternalConnectionType.TCP),
            host = flowOf("192.168.42.1"), port = flowOf(9001),
            btAddress = flowOf("AA:BB:CC:DD:EE:FF"),
        ))
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        assertEquals("the stale BT receiver must never be activated", null, c.activeExternalBtAddress)
    }

    @Test fun restore_tcpEndpointChangedDuringWindow_aborts() = runBlocking {
        // Same transport (TCP) but the operator picked a different receiver mid-startup: host h1 → h2.
        val c = coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = flowOf(ExternalConnectionType.TCP),
            host = switching("h1", "h2"), port = flowOf(9001),
        ))
        c.restoreSavedSourceOnStartup()
        assertEquals("a receiver swap during startup must abort the restore", ProviderChoice.INTERNAL, providerFlow.value)
        assertEquals(null, c.activeExternalTarget)
    }

    @Test fun restore_btToTcpSwitchDuringWindow_doesNotActivateStaleBt() = runBlocking {
        // The operator switched BT → TCP during startup: first read sees BT (addr, no host), the
        // re-read sees TCP (host, no addr). Restore must defer, not activate the stale BT receiver.
        val c = coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = switching(ExternalConnectionType.BT, ExternalConnectionType.TCP),
            host = switching(null, "192.168.42.9"), port = switching(null, 9001),
            btAddress = switching("AA:BB:CC:DD:EE:FF", null),
        ))
        c.restoreSavedSourceOnStartup()
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)   // defers; the operator's own activate wins
        assertEquals(null, c.activeExternalBtAddress)
    }

    @Test fun restore_concurrentOperatorActivation_winsOverStaleRestore() = runBlocking {
        lateinit var c: GnssSourceCoordinator
        val fired = AtomicBoolean(false)
        // When restore reads the BT address, simulate the operator concurrently picking a TCP
        // receiver: that bumps the selection revision, so the (stale) BT restore decision must defer.
        val bt = flow {
            if (fired.compareAndSet(false, true)) c.activateExternalTcpProvider("10.0.0.5", 9000, "operator mid-startup")
            emit("AA:BB:CC:DD:EE:FF")
        }
        c = coordinator(repo(
            source = flowOf(LocationSourceType.EXTERNAL),
            connType = flowOf(ExternalConnectionType.BT),
            btAddress = bt,
        ))
        c.restoreSavedSourceOnStartup()
        assertEquals("the operator's concurrent selection must win", ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        assertEquals("restore must not activate the stale BT receiver", null, c.activeExternalBtAddress)
    }

    // ── activate ─────────────────────────────────────────────────────────────

    @Test fun activateExternal_twiceWithSameTarget_doesNotReconnect() {
        val c = coordinator()
        c.activateExternalTcpProvider("h", 9000, "settings")
        c.activateExternalTcpProvider("h", 9000, "settings again")
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        assertTrue(reconnects.isEmpty())
    }

    @Test fun activateExternal_newHostOrPortWhileActive_reconnectsOncePerChange() {
        val c = coordinator()
        c.activateExternalTcpProvider("h", 9000, "a")
        c.activateExternalTcpProvider("h", 9001, "b")
        c.activateExternalTcpProvider("h", 9001, "b again")
        c.activateExternalTcpProvider("other", 9001, "c")
        assertEquals(listOf("receiver changed to h:9001", "receiver changed to other:9001"), reconnects)
    }

    @Test fun activateExternal_whenAlreadyExternalButNotActivatedThisProcess_reconnects() {
        providerFlow.value = ProviderChoice.EXTERNAL_TCP
        coordinator().activateExternalTcpProvider("h", 9000, "first")
        assertEquals(listOf("receiver changed to h:9000"), reconnects)
    }

    @Test fun activateInternal_fromExternal_switches() {
        val c = coordinator()
        c.activateExternalTcpProvider("h", 9000, "a")
        c.activateInternalProvider("user")
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
        // Back to external with the same target: a provider flip, not a reconnect.
        c.activateExternalTcpProvider("h", 9000, "a")
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        assertTrue(reconnects.isEmpty())
    }

    // ── activate Bluetooth + transport parity / source switching ───────────────

    @Test fun activateExternalBt_twiceSameAddress_doesNotReconnect() {
        val c = coordinator()
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "settings")
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "settings again")
        assertEquals(ProviderChoice.EXTERNAL_BT, providerFlow.value)
        assertTrue(reconnects.isEmpty())
    }

    @Test fun activateExternalBt_newAddressWhileActive_reconnectsOncePerChange() {
        val c = coordinator()
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "a")
        c.activateExternalBtProvider("11:22:33:44:55:66", "b")
        c.activateExternalBtProvider("11:22:33:44:55:66", "b again")
        assertEquals(listOf("receiver changed (bluetooth)"), reconnects)
    }

    @Test fun reconnectExternalBt_isNoOpUnlessBluetoothActive() {
        val c = coordinator()
        c.reconnectExternalBtProvider("while internal")   // active provider is INTERNAL
        assertTrue(reconnects.isEmpty())
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "a")
        c.reconnectExternalBtProvider("user reconnect")
        assertEquals(listOf("user reconnect"), reconnects)
    }

    @Test fun switchingBetweenTcpAndBluetooth_flipsTheActiveProvider() {
        val c = coordinator()
        c.activateExternalTcpProvider("h", 9000, "tcp")
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "to bt")
        assertEquals(ProviderChoice.EXTERNAL_BT, providerFlow.value)
        c.activateInternalProvider("to internal")
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
        c.activateExternalBtProvider("AA:BB:CC:DD:EE:FF", "back to bt")
        assertEquals(ProviderChoice.EXTERNAL_BT, providerFlow.value)
    }

    // ── replay ───────────────────────────────────────────────────────────────

    @Test fun replay_startReturnsPrevious_andEndRestoresIt() {
        providerFlow.value = ProviderChoice.EXTERNAL_TCP
        val c = coordinator()
        val previous = c.startReplay("demo")
        assertEquals(ProviderChoice.EXTERNAL_TCP, previous)
        assertEquals(ProviderChoice.REPLAY, providerFlow.value)
        c.endReplay(previous, "done")
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
    }

    @Test fun replay_endWithPreviousReplay_fallsBackToInternal() {
        val c = coordinator()
        c.startReplay("one")
        val previous = c.startReplay("twice")
        assertEquals(ProviderChoice.REPLAY, previous)
        c.endReplay(previous, "done")
        assertEquals(ProviderChoice.INTERNAL, providerFlow.value)
    }

    @Test fun replay_endAfterUserSwitchedAway_leavesTheNewProvider() {
        val c = coordinator()
        val previous = c.startReplay("demo")
        c.activateExternalTcpProvider("h", 9000, "user picked external")
        c.endReplay(previous, "done")
        assertEquals(ProviderChoice.EXTERNAL_TCP, providerFlow.value)
    }
}
