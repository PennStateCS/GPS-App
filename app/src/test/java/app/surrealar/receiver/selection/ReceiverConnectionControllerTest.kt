package app.surrealar.receiver.selection

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.ExternalReconnectable
import app.surrealar.gnss.source.GnssSourceCoordinator
import app.surrealar.gnss.source.SourceSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.ProfileOrigin
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState
import io.github.pennstatecs.geokit.gnss.receiver.DiscoveredReceiver
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverDeviceInfo
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverDiscovery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 5 receiver selection core on plain JVM: test before switch, attempts, Emlid-only HTTP probing, device GNSS
 * switches, reconnect, capture confirmation, identification and the profile-mismatch rules. A real
 * [GnssSourceCoordinator] over a real [SourceSettings]; the probes and settings are fakes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiverConnectionControllerTest {

    private val settings = FakeReceiverSettings()
    private val provider = MutableStateFlow(ProviderChoice.INTERNAL)
    private val sourceSettings = SourceSettings(provider, MutableStateFlow(emptyList()), MutableStateFlow(null))
    private val reconnects = mutableListOf<String>()
    private val coordinator = GnssSourceCoordinator(sourceSettings, settings,
        object : ExternalReconnectable { override fun reconnectNow(reason: String) { reconnects += reason } })
    private val link = MutableStateFlow(ConnectionState.DISCONNECTED)
    private val deviceInfo = MutableStateFlow<ReceiverDeviceInfo?>(null)
    private val capture = MutableStateFlow(false)

    /** Probe fake: each TCP probe waits for its result; HTTP answers [httpAnswer] at once. */
    private inner class FakeProbe : ReceiverProbe {
        val tcpResults = ArrayDeque<CompletableDeferred<TcpProbeResult>>()
        var tcpCalls = 0
        var httpCalls = 0
        var httpAnswer = false
        /** Ignore cancellation while waiting (a blocking socket read): only the attempt guards can stop it. */
        var ignoreCancellation = false
        fun next(): CompletableDeferred<TcpProbeResult> = CompletableDeferred<TcpProbeResult>().also { tcpResults.addLast(it) }
        override suspend fun tcp(host: String, port: Int): TcpProbeResult {
            tcpCalls++
            val d = tcpResults.removeFirstOrNull() ?: CompletableDeferred(TcpProbeResult.RECEIVING_NMEA)
            return if (ignoreCancellation) withContext(NonCancellable) { d.await() } else d.await()
        }
        override suspend fun http(host: String): Boolean { httpCalls++; return httpAnswer }
    }

    private val probe = FakeProbe()

    /** ReceiverDeviceManager.restartDevice calls (the fake does not clear [deviceInfo]: a slow restart). */
    private var restarts = 0

    private fun TestScope.newController(discovery: ReceiverDiscovery? = null) = ReceiverConnectionController(
        settings = settings, coordinator = coordinator, scope = backgroundScope, probe = probe,
        activeProvider = sourceSettings.activeProvider, externalLink = link, deviceInfo = deviceInfo,
        captureActive = capture, discovery = discovery, clockMs = { 1_000L }, restartDevice = { restarts++ },
        liveFix = liveFix, externalEndpoint = endpoint,
    )

    /** FixSwitchboard.currentFix and ExternalEndpointTracker.attempts stand-ins (item 4). */
    private val liveFix = MutableStateFlow<io.github.pennstatecs.geokit.gnss.model.Fix?>(null)
    private val endpoint = MutableStateFlow(app.surrealar.gnss.external.ExternalEndpointTracker.Attempt(0L, null, null))

    private fun TestScope.controller(discovery: ReceiverDiscovery? = null) = newController(discovery).also { runCurrent() }

    /** A working receiver P (192.168.42.1:9001) saved and active. */
    private fun TestScope.workingExternal() {
        settings.source.value = LocationSourceType.EXTERNAL
        settings.connType.value = ExternalConnectionType.TCP
        settings.host.value = "192.168.42.1"
        settings.port.value = 9001
        coordinator.activateExternalTcpProvider("192.168.42.1", 9001, "test setup")
        link.value = ConnectionState.CONNECTED
        runCurrent()
    }

    private fun assertWorkingExternalUnchanged() {
        assertEquals(emptyList<String>(), settings.writes.toList())
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals("192.168.42.1", settings.host.value)
        assertEquals(9001, settings.port.value)
        assertEquals(LocationSourceType.EXTERNAL, settings.source.value)
        assertEquals("no reconnect to another target", emptyList<String>(), reconnects)
    }

    // ── test before switch ────────────────────────────────────────────────────

    @Test fun `a failed probe leaves the saved receiver and the active provider unchanged`() = runTest {
        workingExternal()
        val c = controller()
        val r = probe.next()
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertTrue(c.state.value.attempt is ConnectionAttempt.Testing)
        r.complete(TcpProbeResult.CONNECT_FAILED)
        runCurrent()

        val a = c.state.value.attempt as ConnectionAttempt.Failed
        assertEquals(ConnectError.Unreachable(9001), a.error)
        assertWorkingExternalUnchanged()
        assertEquals(0, settings.recentWrites)
    }

    @Test fun `an HTTP-only answer is a specific error and changes nothing`() = runTest {
        workingExternal()
        probe.httpAnswer = true
        val c = controller()
        probe.next().complete(TcpProbeResult.CONNECT_FAILED)
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()

        val a = c.state.value.attempt as ConnectionAttempt.Failed
        assertEquals(ConnectError.HttpOnly(9001), a.error)
        assertEquals("Receiver found but NMEA stream not available on port 9001.", a.error.message)
        assertWorkingExternalUnchanged()
    }

    @Test fun `no data and a non-NMEA stream are failures that change nothing`() = runTest {
        workingExternal()
        val c = controller()
        probe.next().complete(TcpProbeResult.CONNECTED_NO_DATA)
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        assertEquals(ConnectError.NoData(9001), (c.state.value.attempt as ConnectionAttempt.Failed).error)

        probe.next().complete(TcpProbeResult.RECEIVING_RTCM_OR_BIN)
        c.connect(ConnectRequest("192.168.42.7", 9002))
        runCurrent()
        assertEquals(ConnectError.NotNmea(9002), (c.state.value.attempt as ConnectionAttempt.Failed).error)
        assertWorkingExternalUnchanged()
    }

    @Test fun `a receiver streaming valid NMEA without a fix is reachable and switched to`() = runTest {
        val c = controller()
        probe.next().complete(TcpProbeResult.RECEIVING_NMEA_NO_POSITION)
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        val a = c.state.value.attempt as ConnectionAttempt.Succeeded
        assertTrue("reported as reachable without a position yet", a.noPositionYet)
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals(LocationSourceType.EXTERNAL, settings.source.value)

        probe.next().complete(TcpProbeResult.RECEIVING_NMEA_NO_POSITION)
        assertEquals(ReceiverTestResult.Reachable(ReceiverTarget("10.0.0.5", 9000), null, noPositionYet = true),
            c.test(ConnectRequest("10.0.0.5", 9000, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP)))
    }

    @Test fun `dollar text that is not valid NMEA fails with an actionable message and changes nothing`() = runTest {
        workingExternal()
        val c = controller()
        probe.next().complete(TcpProbeResult.INVALID_NMEA)
        c.connect(ConnectRequest("192.168.42.7", 9002))
        runCurrent()
        val e = (c.state.value.attempt as ConnectionAttempt.Failed).error
        assertEquals(ConnectError.NotNmea(9002, malformedNmea = true), e)
        assertTrue(e.message, e.message.contains("not valid NMEA"))
        assertWorkingExternalUnchanged()
    }

    @Test fun `success saves in order, then activates, and remembers the receiver`() = runTest {
        val c = controller()
        val providerAtWrite = mutableListOf<ProviderChoice>()
        settings.onWrite = { providerAtWrite += provider.value }
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001, name = "Base")))
        runCurrent()

        assertEquals(listOf("connType=TCP", "tcp=192.168.42.7:9001", "source=EXTERNAL"), settings.writes.toList())
        assertEquals("every write happened before activation", List(3) { ProviderChoice.INTERNAL }, providerAtWrite)
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        val a = c.state.value.attempt as ConnectionAttempt.Succeeded
        assertEquals(ReceiverTarget("192.168.42.7", 9001), a.target)
        assertEquals("Base", settings.name.value)
        val recent = settings.recent.value.single()
        assertEquals("192.168.42.7", recent.host)
        assertEquals(9001, recent.port)
        assertEquals(ExternalReceiverProfile.DEFAULT.prefKey, recent.profileKey)
        assertEquals("Base", recent.name)
        assertEquals(1_000L, recent.lastConnectedMs)
    }

    @Test fun `a profile picked for the connection is saved as the user's before the source`() = runTest {
        val c = controller()
        c.connect(ConnectRequest("10.0.0.5", 9000, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP))
        runCurrent()
        assertEquals(listOf("connType=TCP", "tcp=10.0.0.5:9000", "profile=generic_nmea_tcp/user", "source=EXTERNAL"),
            settings.writes.toList())
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
    }

    @Test fun `switching to another receiver while external reconnects to the new target`() = runTest {
        workingExternal()
        val c = controller()
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        assertEquals(listOf("receiver changed to 192.168.42.7:9001"), reconnects)
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
    }

    // ── attempts ──────────────────────────────────────────────────────────────

    @Test fun `duplicate taps for the target being tested are ignored`() = runTest {
        val c = controller()
        val r = probe.next()
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals(ConnectStart.DUPLICATE_IGNORED, c.connect(ConnectRequest(" 192.168.42.7 ", 9001)))
        assertEquals(ConnectStart.DUPLICATE_IGNORED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        runCurrent()
        r.complete(TcpProbeResult.RECEIVING_NMEA)
        runCurrent()
        assertEquals(1, probe.tcpCalls)
        assertEquals(1, settings.writes.count { it == "source=EXTERNAL" })
    }

    @Test fun `a superseded attempt never saves or activates, even when its probe finishes`() = runTest {
        probe.ignoreCancellation = true
        val c = controller()
        val first = probe.next()
        val second = probe.next()
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        c.connect(ConnectRequest("192.168.42.8", 9001))      // supersedes the first
        runCurrent()
        first.complete(TcpProbeResult.RECEIVING_NMEA)         // the old probe still delivers NMEA
        runCurrent()
        assertEquals("nothing saved for the superseded attempt", emptyList<String>(), settings.writes.toList())
        assertEquals(ProviderChoice.INTERNAL, provider.value)

        second.complete(TcpProbeResult.CONNECT_FAILED)
        runCurrent()
        assertEquals(emptyList<String>(), settings.writes.toList())
        assertEquals(ProviderChoice.INTERNAL, provider.value)
        assertTrue(c.state.value.attempt is ConnectionAttempt.Failed)
    }

    @Test fun `selecting device GNSS during a probe cancels it and External is never activated`() = runTest {
        probe.ignoreCancellation = true
        settings.source.value = LocationSourceType.EXTERNAL
        val c = controller()
        val r = probe.next()
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        c.selectInternal("settings")
        assertEquals("device GNSS active at once", ProviderChoice.INTERNAL, provider.value)
        r.complete(TcpProbeResult.RECEIVING_NMEA)
        runCurrent()

        assertEquals(ProviderChoice.INTERNAL, provider.value)
        assertEquals(listOf("mock=false", "source=INTERNAL"), settings.writes.toList())
        assertEquals(ConnectionAttempt.Idle, c.state.value.attempt)
    }

    @Test fun `disconnect switches to device GNSS and clears the saved receiver`() = runTest {
        workingExternal()
        val c = controller()
        c.disconnect()
        assertEquals(ProviderChoice.INTERNAL, provider.value)
        runCurrent()
        assertEquals(listOf("mock=false", "source=INTERNAL", "clearTcp"), settings.writes.toList())
        assertNull(settings.host.value)
    }

    @Test fun `external to device GNSS and back`() = runTest {
        workingExternal()
        val c = controller()
        c.selectInternal()
        runCurrent()
        assertEquals(ProviderChoice.INTERNAL, provider.value)
        assertEquals(LocationSourceType.INTERNAL, settings.source.value)
        assertEquals("device GNSS selected: nothing saved to reconnect", ConnectStart.NOTHING_SAVED, c.reconnectSaved())

        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.1", 9001)))
        runCurrent()
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals(LocationSourceType.EXTERNAL, settings.source.value)
        assertTrue(c.state.value.attempt is ConnectionAttempt.Succeeded)
    }

    @Test fun `reconnectSaved tests the saved receiver, and is a no-op without one`() = runTest {
        val c = controller()
        assertEquals(ConnectStart.NOTHING_SAVED, c.reconnectSaved())

        settings.source.value = LocationSourceType.EXTERNAL
        settings.host.value = "192.168.42.1"
        settings.port.value = 9001
        runCurrent()
        assertEquals(ConnectStart.STARTED, c.reconnectSaved())
        runCurrent()
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals(1, probe.tcpCalls)

        // Streaming from that receiver now: nothing to test or switch.
        link.value = ConnectionState.CONNECTED
        runCurrent()
        assertEquals(ConnectStart.ALREADY_ACTIVE, c.reconnectSaved())
        assertEquals(1, probe.tcpCalls)
    }

    // ── Bluetooth (Part V: no probe; persist + activate EXTERNAL_BT) ────────────

    @Test fun `connectBluetooth persists the paired receiver and activates Bluetooth without any probe`() = runTest {
        val c = controller()
        assertEquals(ConnectStart.STARTED, c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach RS2+"))
        runCurrent()
        assertEquals("no TCP probe runs for Bluetooth", 0, probe.tcpCalls)
        assertEquals(ProviderChoice.EXTERNAL_BT, provider.value)
        assertEquals("AA:BB:CC:DD:EE:FF", coordinator.activeExternalBtAddress)
        assertEquals("AA:BB:CC:DD:EE:FF", settings.btAddress.value)
        assertEquals("Reach RS2+", settings.btName.value)
        assertEquals(ExternalConnectionType.BT, settings.connType.value)
        assertEquals(LocationSourceType.EXTERNAL, settings.source.value)
        assertEquals(listOf("bt=AA:BB:CC:DD:EE:FF", "connType=BT", "source=EXTERNAL"), settings.writes.toList())
        // The selection state reflects the saved Bluetooth receiver.
        assertEquals("AA:BB:CC:DD:EE:FF", c.state.value.savedBtAddress)
        assertEquals(ExternalConnectionType.BT, c.state.value.connType)
    }

    @Test fun `a blank Bluetooth address is rejected`() = runTest {
        val c = controller()
        assertEquals(ConnectStart.INVALID, c.connectBluetooth("   "))
        runCurrent()
        assertEquals(emptyList<String>(), settings.writes.toList())
    }

    @Test fun `switching to Bluetooth during a capture needs confirmation, then connects`() = runTest {
        workingExternal()
        capture.value = true
        val c = controller()
        assertEquals(ConnectStart.NEEDS_CAPTURE_CONFIRMATION, c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach"))
        assertEquals(emptyList<String>(), settings.writes.toList())
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)

        assertEquals(ConnectStart.STARTED, c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach", confirmCaptureStop = true))
        runCurrent()
        assertEquals(ProviderChoice.EXTERNAL_BT, provider.value)
    }

    @Test fun `reconnectSaved for a saved Bluetooth receiver activates Bluetooth, and reconnects when already active`() = runTest {
        settings.source.value = LocationSourceType.EXTERNAL
        settings.connType.value = ExternalConnectionType.BT
        settings.btAddress.value = "AA:BB:CC:DD:EE:FF"
        settings.btName.value = "Reach RS4 Pro"
        val c = controller()
        assertEquals(ConnectStart.STARTED, c.reconnectSaved())
        runCurrent()
        assertEquals(ProviderChoice.EXTERNAL_BT, provider.value)
        assertEquals("AA:BB:CC:DD:EE:FF", coordinator.activeExternalBtAddress)
        reconnects.clear()

        // Already the active Bluetooth target: reconnectSaved tells the adapter to reconnect.
        assertEquals(ConnectStart.STARTED, c.reconnectSaved())
        runCurrent()
        assertTrue("adapter reconnect requested", reconnects.any { it.contains("reconnect saved bluetooth", ignoreCase = true) })
    }

    // ── Bluetooth per-device model (can't self-identify; remembered by MAC) ─────

    @Test fun `setProfileByUser over Bluetooth records the model for this device and confirms it`() = runTest {
        val c = controller()
        c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach")
        runCurrent()
        assertTrue("model unknown until the user sets it", c.state.value.btModelUnconfirmed)

        c.setProfileByUser(ExternalReceiverProfile.REACH_RS4)
        runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertEquals(ProfileOrigin.USER, settings.origin.value)
        assertEquals("remembered by MAC (lower-cased)", "reach_rs4", settings.btProfiles.value["aa:bb:cc:dd:ee:ff"])
        assertFalse("now confirmed for this device", c.state.value.btModelUnconfirmed)
    }

    @Test fun `setProfileByUser over TCP records no per-device Bluetooth model`() = runTest {
        workingExternal()
        val c = controller()
        c.setProfileByUser(ExternalReceiverProfile.REACH_RS4)
        runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertEquals(ProfileOrigin.USER, settings.origin.value)
        assertEquals("no per-device write for TCP", emptyMap<String, String>(), settings.btProfiles.value)
    }

    @Test fun `connecting a Bluetooth device restores its remembered model over an inherited profile`() = runTest {
        settings.btProfiles.value = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS4.prefKey)
        settings.profile.value = ExternalReceiverProfile.REACH_RS2_PLUS   // left active by an earlier receiver
        val c = controller()
        c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach")
        runCurrent()
        assertEquals("the per-device model wins over whatever was active",
            ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertEquals(ProfileOrigin.USER, settings.origin.value)
        assertFalse(c.state.value.btModelUnconfirmed)
    }

    @Test fun `connecting a Bluetooth device with no remembered model and the default active keeps the default, unconfirmed`() = runTest {
        settings.profile.value = ExternalReceiverProfile.REACH_RS2_PLUS   // == DEFAULT: nothing to reset
        val c = controller()
        c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach")
        runCurrent()
        assertEquals("connecting never guesses a model", ExternalReceiverProfile.DEFAULT, settings.profile.value)
        assertTrue(c.state.value.btModelUnconfirmed)
        assertEquals("connecting records nothing on its own", emptyMap<String, String>(), settings.btProfiles.value)
    }

    @Test fun `connecting a Bluetooth device with no remembered model leaves a TCP receiver's profile untouched`() = runTest {
        // The external receiver profile is ONE setting shared by TCP and Bluetooth. A previous TCP receiver left RS4
        // active (the user's choice, origin USER). Connecting an unconfirmed Bluetooth device must NOT overwrite it:
        // doing so would silently change the TCP receiver's antenna offset on the next TCP reconnect. The device is
        // still flagged unconfirmed from the per-MAC map, and a capture over it forces the default offset + an
        // acknowledgment (CaptureViewModel), so the height is safe without clobbering the shared setting.
        settings.profile.value = ExternalReceiverProfile.REACH_RS4
        settings.origin.value = ProfileOrigin.USER
        val c = controller()
        c.connectBluetooth("AA:BB:CC:DD:EE:FF", "Reach")
        runCurrent()
        assertEquals("the TCP receiver's profile is preserved, not clobbered",
            ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertEquals("and its user origin is preserved", ProfileOrigin.USER, settings.origin.value)
        assertTrue("the Bluetooth device is still unconfirmed (no per-MAC model)", c.state.value.btModelUnconfirmed)
        assertEquals("connecting records nothing on its own", emptyMap<String, String>(), settings.btProfiles.value)
    }

    // ── Emlid-only HTTP ───────────────────────────────────────────────────────

    @Test fun `a Generic NMEA receiver gets no HTTP probe`() = runTest {
        settings.profile.value = ExternalReceiverProfile.GENERIC_NMEA_TCP
        val c = controller()
        probe.next().complete(TcpProbeResult.CONNECT_FAILED)
        c.connect(ConnectRequest("10.0.0.5", 9000))
        runCurrent()
        assertEquals(0, probe.httpCalls)
        assertEquals(ConnectError.Unreachable(9000), (c.state.value.attempt as ConnectionAttempt.Failed).error)

        // Also when Generic is picked for the connection while an Emlid profile is stored.
        settings.profile.value = ExternalReceiverProfile.REACH_RS4
        c.connect(ConnectRequest("10.0.0.6", 9000, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP))
        runCurrent()
        assertEquals(0, probe.httpCalls)
    }

    @Test fun `an Emlid profile asks the HTTP API alongside the NMEA sniff`() = runTest {
        settings.profile.value = ExternalReceiverProfile.REACH_RS4
        val c = controller()
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        assertEquals(1, probe.httpCalls)
    }

    // ── capture safety ────────────────────────────────────────────────────────

    @Test fun `switching receivers during a capture needs confirmation and starts nothing until confirmed`() = runTest {
        workingExternal()
        capture.value = true
        val c = controller()
        assertEquals(ConnectStart.NEEDS_CAPTURE_CONFIRMATION, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals(0, probe.tcpCalls)
        assertEquals(ConnectionAttempt.Idle, c.state.value.attempt)
        assertEquals("the active receiver itself needs no confirmation", ConnectStart.ALREADY_ACTIVE,
            c.connect(ConnectRequest("192.168.42.1", 9001)))

        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001), confirmCaptureStop = true))
        runCurrent()
        assertEquals("tcp=192.168.42.7:9001", settings.writes[1])
    }

    // ── identification and the profile ────────────────────────────────────────

    private fun info(model: String?, host: String = "192.168.42.1", serial: String? = "SN1") =
        ReceiverDeviceInfo(host = host, name = "reach-base", model = model, firmware = "34.10", serial = serial)

    @Test fun `a reported model replaces a default profile, never the host or port`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.DEFAULT
        val c = controller()
        val events = mutableListOf<ReceiverSelectionEvent>()
        backgroundScope.launchCollect(c, events)
        deviceInfo.value = info("Reach RS4")
        runCurrent()

        assertEquals(ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertEquals(ProfileOrigin.RECEIVER, settings.origin.value)
        assertEquals(listOf("profile=reach_rs4/receiver"), settings.writes.filter { it.startsWith("profile=") })
        // Phase 5 fix: the receiver's own name also fills the blank saved name (host/port unchanged).
        assertEquals(listOf("tcp=192.168.42.1:9001"), settings.writes.filter { it.startsWith("tcp=") })
        assertEquals("reach-base", settings.name.value)
        assertEquals("192.168.42.1", settings.host.value)
        assertEquals(9001, settings.port.value)
        assertEquals(ReceiverSelectionEvent.ProfileAutoApplied(ExternalReceiverProfile.REACH_RS2_PLUS, ExternalReceiverProfile.REACH_RS4, "Reach RS4"),
            events.single())
        assertNull(c.state.value.mismatch)
        val id = c.state.value.identity!!
        assertTrue(id.modelVerified)
        // The recent entry carries what the receiver reported.
        val recent = settings.recent.value.single()
        assertEquals("Reach RS4", recent.model)
        assertEquals("SN1", recent.serial)
        assertEquals("34.10", recent.firmware)
    }

    @Test fun `a user-chosen profile is never replaced and a mismatch is shown instead`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.USER
        val c = controller()
        deviceInfo.value = info("Reach RS4 Pro")
        runCurrent()

        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
        assertTrue(settings.writes.none { it.startsWith("profile=") })
        val m = c.state.value.mismatch!!
        assertEquals(ExternalReceiverProfile.REACH_RS4_PRO, m.reportedProfile)
        assertEquals(MismatchReason.PROFILE_SET_BY_USER, m.reason)

        // "Keep": the profile stays, marked as the user's; the banner goes.
        c.keepCurrentProfile()
        runCurrent()
        assertNull(c.state.value.mismatch)
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
    }

    @Test fun `use the reported profile from the banner`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.USER
        val c = controller()
        deviceInfo.value = info("Reach RS4 Pro")
        runCurrent()
        assertEquals(ApplyProfileResult.APPLIED, c.applyReportedProfile())
        runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS4_PRO, settings.profile.value)
        assertEquals(ProfileOrigin.RECEIVER, settings.origin.value)
        assertNull(c.state.value.mismatch)
    }

    @Test fun `no automatic profile change during a capture`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.DEFAULT
        capture.value = true
        val c = controller()
        deviceInfo.value = info("Reach RS4")
        runCurrent()

        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
        assertEquals(MismatchReason.CAPTURE_ACTIVE, c.state.value.mismatch!!.reason)
        assertEquals(ApplyProfileResult.NEEDS_CAPTURE_CONFIRMATION, c.applyReportedProfile())
        runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)

        // Capture over: the default profile is now replaced.
        capture.value = false
        runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS4, settings.profile.value)
    }

    @Test fun `unknown, ambiguous or stale reports keep the profile`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.DEFAULT
        val c = controller()
        for (i in listOf(info("Reach RS2"), info("Reach RS3"), info(null), info("Reach RS4", host = "192.168.42.99"))) {
            deviceInfo.value = i
            runCurrent()
            assertNull(c.state.value.mismatch)
        }
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
        assertTrue(settings.writes.none { it.startsWith("profile=") })
        assertNull("info for another host is not this receiver's identity", c.state.value.identity)

        // Device GNSS active: a report (left over) identifies nothing.
        provider.value = ProviderChoice.INTERNAL
        deviceInfo.value = info("Reach RS4")
        runCurrent()
        assertNull(c.state.value.identity)
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
    }

    private fun CoroutineScope.launchCollect(c: ReceiverConnectionController, into: MutableList<ReceiverSelectionEvent>) =
        launch(start = CoroutineStart.UNDISPATCHED) { c.events.collect { into += it } }

    // ── test(): probe only, no switch (manual dialog "Test connection") ──────────

    @Test fun `test reports NMEA without saving, switching or changing the attempt state`() = runTest {
        workingExternal()
        val c = controller()
        val r = c.test(ConnectRequest("192.168.42.7", 9002, profile = ExternalReceiverProfile.REACH_RS4))
        assertEquals(ReceiverTestResult.Reachable(ReceiverTarget("192.168.42.7", 9002), httpReachable = false), r)
        assertEquals("the Emlid profile asked HTTP once", 1, probe.httpCalls)
        assertEquals(ConnectionAttempt.Idle, c.state.value.attempt)
        assertWorkingExternalUnchanged()
        assertEquals(0, settings.recentWrites)
    }

    @Test fun `test failures are classified like connect and change nothing`() = runTest {
        workingExternal()
        probe.httpAnswer = true
        val c = controller()
        probe.next().complete(TcpProbeResult.CONNECT_FAILED)
        val r = c.test(ConnectRequest("192.168.42.7", 9002, profile = ExternalReceiverProfile.REACH_RS2_PLUS))
        assertEquals(ReceiverTestResult.Failed(ReceiverTarget("192.168.42.7", 9002), ConnectError.HttpOnly(9002)), r)
        assertWorkingExternalUnchanged()
    }

    @Test fun `test of a Generic NMEA receiver makes no Emlid request and invalid input is rejected`() = runTest {
        val c = controller()
        c.test(ConnectRequest("10.0.0.5", 9000, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP))
        assertEquals(0, probe.httpCalls)
        assertEquals(1, probe.tcpCalls)
        assertEquals(ReceiverTestResult.Invalid, c.test(ConnectRequest(" ", 9000)))
        assertEquals(ReceiverTestResult.Invalid, c.test(ConnectRequest("10.0.0.5", 0)))
        assertEquals("invalid input never probes", 1, probe.tcpCalls)
        assertEquals(emptyList<String>(), settings.writes.toList())
        assertEquals(ProviderChoice.INTERNAL, provider.value)
    }

    // ── review fixes (M2–M5, L8, L9, saved name) ────────────────────────────────

    @Test fun `a capture that starts during the probe stops the switch until confirmed`() = runTest {
        workingExternal()
        val c = controller()
        val r = probe.next()
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        runCurrent()
        capture.value = true                     // the user starts a capture while the test runs
        r.complete(TcpProbeResult.RECEIVING_NMEA)
        runCurrent()

        assertEquals(ConnectError.CaptureStarted, (c.state.value.attempt as ConnectionAttempt.Failed).error)
        assertWorkingExternalUnchanged()
        assertEquals(0, settings.recentWrites)

        assertEquals(ConnectStart.NEEDS_CAPTURE_CONFIRMATION, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001), confirmCaptureStop = true))
        runCurrent()
        assertEquals("192.168.42.7", settings.host.value)
        assertTrue(c.state.value.attempt is ConnectionAttempt.Succeeded)
    }

    @Test fun `connect reads live values right after construction`() = runTest {
        workingExternal()
        capture.value = true
        val c = newController()                  // no runCurrent: none of the state collectors has run yet
        assertEquals(ConnectStart.ALREADY_ACTIVE, c.connect(ConnectRequest("192.168.42.1", 9001)))
        assertEquals(ConnectStart.NEEDS_CAPTURE_CONFIRMATION, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals(0, probe.tcpCalls)
    }

    @Test fun `the previous unit's report at the same address never auto-applies after a switch`() = runTest {
        settings.origin.value = ProfileOrigin.DEFAULT
        settings.host.value = "192.168.42.1"; settings.port.value = 9001
        // Unit A (an RS4) was identified at the hotspot address; its report is still on hand.
        deviceInfo.value = info("Reach RS4", serial = "SN-A")
        val c = controller()
        c.connect(ConnectRequest("192.168.42.1", 9001))     // unit B, same hotspot IP
        runCurrent()

        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals(1, restarts)
        assertNull("the old report identifies nothing", c.state.value.identity)
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
        assertTrue(settings.writes.none { it.startsWith("profile=") })

        // A link reconnect fences again; still the old report: nothing.
        link.value = ConnectionState.RECONNECTING; runCurrent()
        link.value = ConnectionState.CONNECTED; runCurrent()
        assertEquals(2, restarts)
        assertNull(c.state.value.identity)
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)

        // B's own fresh report identifies it.
        deviceInfo.value = info("Reach RS2+", serial = "SN-B")
        runCurrent()
        assertEquals("SN-B", c.state.value.identity!!.serial)
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, settings.profile.value)
    }

    @Test fun `a link reconnect waits for a fresh report before identifying`() = runTest {
        workingExternal()
        settings.origin.value = ProfileOrigin.USER
        deviceInfo.value = info("Reach RS4 Pro")
        val c = controller()
        assertTrue(c.state.value.mismatch != null)
        link.value = ConnectionState.RECONNECTING; runCurrent()
        link.value = ConnectionState.CONNECTED; runCurrent()
        assertNull(c.state.value.identity)
        assertNull(c.state.value.mismatch)
        deviceInfo.value = null; runCurrent()             // the restarted device clears and polls again
        deviceInfo.value = info("Reach RS4 Pro"); runCurrent()
        assertEquals(ExternalReceiverProfile.REACH_RS4_PRO, c.state.value.mismatch!!.reportedProfile)
    }

    private class FakeDiscovery : ReceiverDiscovery {
        var calls = 0
        override suspend fun discover(timeoutMs: Long): List<DiscoveredReceiver> {
            calls++
            return listOf(DiscoveredReceiver("192.168.42.1", "reach-a", nmeaPort = 9001))
        }
    }

    @Test fun `the network scan runs only for an Emlid profile or when asked explicitly`() = runTest {
        settings.profile.value = ExternalReceiverProfile.GENERIC_NMEA_TCP
        val d = FakeDiscovery()
        val c = controller(d)
        assertEquals(false, c.scanNetwork())
        runCurrent()
        assertEquals("no implicit Emlid sweep for Generic NMEA", 0, d.calls)
        assertEquals(NetworkScanState.Idle, c.state.value.scan)

        assertEquals(true, c.scanNetwork(emlidScan = true))   // "Scan for Emlid receivers"
        runCurrent()
        assertEquals(1, d.calls)
        assertEquals(1, (c.state.value.scan as NetworkScanState.Done).results.size)

        settings.profile.value = ExternalReceiverProfile.REACH_RS4
        runCurrent()
        assertEquals(true, c.scanNetwork())
        runCurrent()
        assertEquals(2, d.calls)
    }

    @Test fun `a failed settings write leaves the previous receiver saved and active`() = runTest {
        workingExternal()
        settings.name.value = "Rover"
        val c = controller()
        settings.failNextCommit = true
        c.connect(ConnectRequest("192.168.42.7", 9002, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP, name = "Other"))
        runCurrent()

        assertTrue((c.state.value.attempt as ConnectionAttempt.Failed).error is ConnectError.Unexpected)
        assertWorkingExternalUnchanged()
        assertEquals("Rover", settings.name.value)
        assertEquals(ExternalReceiverProfile.DEFAULT, settings.profile.value)
        assertEquals(0, settings.receiverCommits)
        assertEquals(0, settings.recentWrites)
    }

    @Test fun `the settings of a switch are saved in one transaction`() = runTest {
        val c = controller()
        c.connect(ConnectRequest("10.0.0.5", 9000, profile = ExternalReceiverProfile.GENERIC_NMEA_TCP))
        runCurrent()
        assertEquals(1, settings.receiverCommits)
    }

    @Test fun `a repeat connect while the new receiver is still connecting does not probe again`() = runTest {
        val c = controller()
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        runCurrent()
        assertTrue(c.state.value.attempt is ConnectionAttempt.Succeeded)
        link.value = ConnectionState.CONNECTING
        runCurrent()
        assertEquals(ConnectStart.ALREADY_ACTIVE, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals(ConnectStart.ALREADY_ACTIVE, c.reconnectSaved())
        assertEquals(1, probe.tcpCalls)
        assertEquals(1, settings.receiverCommits)
    }

    @Test fun `reconnectSaved of the active but dropped receiver makes the adapter reconnect`() = runTest {
        workingExternal()
        link.value = ConnectionState.RECONNECTING
        val c = controller()
        assertEquals(ConnectStart.STARTED, c.reconnectSaved())
        runCurrent()
        assertEquals(1, probe.tcpCalls)
        assertEquals(listOf("reconnect saved receiver #1"), reconnects)
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)

        // A plain connect to the same (active) target keeps the stream: no forced reconnect.
        link.value = ConnectionState.ERROR
        runCurrent()
        c.connect(ConnectRequest("192.168.42.1", 9001))
        runCurrent()
        assertEquals(1, reconnects.size)
    }

    // ── item 6: switching / persistence races (controlled suspension points, no timing) ─────────

    /** Saved selection and active provider agree. */
    private fun assertConsistent(expected: LocationSourceType) {
        assertEquals("saved selection", expected, settings.source.value)
        assertEquals("active provider",
            if (expected == LocationSourceType.EXTERNAL) ProviderChoice.EXTERNAL_TCP else ProviderChoice.INTERNAL, provider.value)
    }

    @Test fun `device GNSS chosen while a passed test is saving - the commit never activates and Internal is saved last`() = runTest {
        workingExternal()
        settings.profile.value = ExternalReceiverProfile.REACH_RS4
        settings.name.value = "Rover"
        val c = controller()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        settings.commitGate = gate
        c.connect(ConnectRequest("192.168.42.7", 9002))
        runCurrent()
        assertTrue("suspended inside the NonCancellable commit", c.state.value.attempt is ConnectionAttempt.Switching)

        c.selectInternal("picker")
        assertEquals("device GNSS active at once", ProviderChoice.INTERNAL, provider.value)
        runCurrent()
        assertEquals("the device GNSS save waits for the commit (switchLock)", 0, settings.internalCommits)

        gate.complete(Unit)
        runCurrent()
        assertConsistent(LocationSourceType.INTERNAL)
        assertEquals(listOf("connType=TCP", "tcp=192.168.42.7:9002", "source=EXTERNAL", "mock=false", "source=INTERNAL"),
            settings.writes.toList())
        assertEquals(ConnectionAttempt.Idle, c.state.value.attempt)
        assertEquals("the obsolete attempt is not remembered as connected", 0, settings.recentWrites)
        assertEquals("no reconnect to the obsolete target", emptyList<String>(), reconnects)
        assertEquals("receiver-specific settings kept", ExternalReceiverProfile.REACH_RS4, settings.profile.value)
        assertNull(c.state.value.selectionSaveError)
    }

    @Test fun `A saving, B testing, then device GNSS - neither A nor B activates`() = runTest {
        probe.ignoreCancellation = true
        val c = controller()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        settings.commitGate = gate
        c.connect(ConnectRequest("192.168.42.7", 9001))           // A: test passes, commit suspends
        runCurrent()
        val bProbe = probe.next()
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.8", 9001)))   // B supersedes
        runCurrent()
        c.selectInternal()
        gate.complete(Unit)
        runCurrent()
        bProbe.complete(TcpProbeResult.RECEIVING_NMEA)            // B's (uncancellable) probe still delivers
        runCurrent()

        assertConsistent(LocationSourceType.INTERNAL)
        assertEquals("only A's commit and the device GNSS save were written", 1, settings.receiverCommits)
        assertEquals(1, settings.internalCommits)
        assertEquals(ConnectionAttempt.Idle, c.state.value.attempt)
    }

    @Test fun `device GNSS then a newer receiver - the newer receiver ends saved and active`() = runTest {
        val c = controller()
        val internalGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        settings.internalGate = internalGate
        workingExternal()
        c.selectInternal()
        runCurrent()                                             // device GNSS save suspended (holds switchLock)
        assertEquals(ConnectStart.STARTED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        runCurrent()
        assertTrue("B's commit waits behind the device GNSS save", c.state.value.attempt is ConnectionAttempt.Testing)
        assertEquals(0, settings.receiverCommits)
        internalGate.complete(Unit)
        runCurrent()

        assertConsistent(LocationSourceType.EXTERNAL)
        assertEquals("192.168.42.7", settings.host.value)
        assertTrue(c.state.value.attempt is ConnectionAttempt.Succeeded)
    }

    @Test fun `A saving, device GNSS, then B - B ends saved and active`() = runTest {
        val c = controller()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        settings.commitGate = gate
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        c.selectInternal()
        c.connect(ConnectRequest("192.168.42.8", 9001))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertConsistent(LocationSourceType.EXTERNAL)
        assertEquals("192.168.42.8", settings.host.value)
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals("192.168.42.8" to 9001, coordinator.activeExternalTarget)
    }

    @Test fun `a repeat tap while the passed test is saving starts nothing`() = runTest {
        val c = controller()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        settings.commitGate = gate
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        assertEquals(ConnectStart.DUPLICATE_IGNORED, c.connect(ConnectRequest("192.168.42.7", 9001)))
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, probe.tcpCalls)
        assertEquals(1, settings.receiverCommits)
        assertConsistent(LocationSourceType.EXTERNAL)
    }

    @Test fun `the device GNSS save is one transaction and a failed write is retried`() = runTest {
        workingExternal()
        settings.mock.value = true
        val c = controller()
        settings.failInternalSaves = 1
        c.selectInternal()
        runCurrent()
        assertConsistent(LocationSourceType.INTERNAL)
        assertEquals(false, settings.mock.value)
        assertEquals(1, settings.internalCommits)
        assertNull(c.state.value.selectionSaveError)
        assertEquals("host/port kept (selectInternal)", "192.168.42.1", settings.host.value)
    }

    @Test fun `a device GNSS save that keeps failing is reported, never half-applied`() = runTest {
        workingExternal()
        settings.mock.value = true
        val c = controller()
        settings.failInternalSaves = 2
        c.selectInternal()
        runCurrent()
        assertEquals("device GNSS stays active (the user's choice)", ProviderChoice.INTERNAL, provider.value)
        assertEquals("nothing half-applied", true, settings.mock.value)
        assertEquals(LocationSourceType.EXTERNAL, settings.source.value)
        assertTrue(c.state.value.selectionSaveError != null)
        // The next successful save clears it.
        c.selectInternal()
        runCurrent()
        assertConsistent(LocationSourceType.INTERNAL)
        assertNull(c.state.value.selectionSaveError)
    }

    @Test fun `a reconnect keeps the saved name and a reported name fills a blank one`() = runTest {
        workingExternal()
        settings.name.value = "Base"
        link.value = ConnectionState.RECONNECTING
        val c = controller()
        c.reconnectSaved()                                   // no name in the request
        runCurrent()
        assertEquals("Base", settings.name.value)

        // Another receiver without a name: the old name is not carried over.
        c.connect(ConnectRequest("192.168.42.7", 9001))
        runCurrent()
        assertEquals("", settings.name.value)
        // Its own (fresh) report fills the blank name ...
        deviceInfo.value = info("Reach RS2+", host = "192.168.42.7", serial = "SN7")
        runCurrent()
        assertEquals("reach-base", settings.name.value)
        // ... but never replaces one the user entered.
        settings.name.value = "My rover"
        deviceInfo.value = ReceiverDeviceInfo(host = "192.168.42.7", name = "other-name", model = "Reach RS2+", firmware = "34.10", serial = "SN7")
        runCurrent()
        assertEquals("My rover", settings.name.value)
    }

    // ── item 4: live positioning source vs selected receiver (controller integration) ──────────

    private fun extFix(t: Long) = LiveSourceRulesTest.fix(io.github.pennstatecs.geokit.gnss.model.Provider.EXTERNAL_TCP, t)
    private fun devFix(t: Long) = LiveSourceRulesTest.fix(io.github.pennstatecs.geokit.gnss.model.Provider.INTERNAL, t)
    private fun endpointRead(host: String, port: Int) {
        endpoint.value = app.surrealar.gnss.external.ExternalEndpointTracker.Attempt(endpoint.value.seq + 1, host, port)
    }

    @Test fun `startup with External saved - device fixes first, then the restored receiver once its own fix arrives`() = runTest {
        settings.source.value = LocationSourceType.EXTERNAL
        settings.host.value = "192.168.42.1"; settings.port.value = 9001; settings.name.value = "Base"
        val c = controller()
        assertEquals(LiveSourceKind.NONE, c.liveSource.value.kind)
        assertEquals(SourceTransition.ExternalNotActive(ReceiverTarget("192.168.42.1", 9001)), c.liveSource.value.transition)

        liveFix.value = devFix(1); runCurrent()
        assertEquals(LiveSourceKind.DEVICE, c.liveSource.value.kind)
        assertNull("the saved receiver is not proof of the live source", c.liveSource.value.external)

        // GnssSourceCoordinator.restoreSavedSourceOnStartup activates External; the switchboard clears the fix.
        coordinator.activateExternalTcpProvider("192.168.42.1", 9001, "startup")
        liveFix.value = null
        link.value = ConnectionState.CONNECTING; runCurrent()
        assertEquals(SourceTransition.Connecting(ReceiverTarget("192.168.42.1", 9001)), c.liveSource.value.transition)
        endpointRead("192.168.42.1", 9001)
        link.value = ConnectionState.CONNECTED; runCurrent()
        assertEquals(SourceTransition.WaitingForPosition(ReceiverTarget("192.168.42.1", 9001)), c.liveSource.value.transition)

        val f = extFix(2)
        liveFix.value = f; runCurrent()
        val live = c.liveSource.value
        assertEquals(LiveSourceKind.EXTERNAL, live.kind)
        assertSame(f, live.fix)
        assertEquals("Base", live.external!!.name)
        assertNull(live.transition)

        // A fresh report for this host attaches the identity.
        deviceInfo.value = info("Reach RS4"); runCurrent()
        assertEquals("SN1", c.liveSource.value.external!!.identity!!.serial)
    }

    @Test fun `rapid switching A to B to device GNSS never shows A's fix as B's`() = runTest {
        workingExternal()
        endpointRead("192.168.42.1", 9001)
        deviceInfo.value = info("Reach RS4", serial = "SN-A")
        val c = controller()
        val fa = extFix(1)
        liveFix.value = fa; runCurrent()
        assertEquals(LiveSourceKind.EXTERNAL, c.liveSource.value.kind)
        assertEquals("SN-A", c.liveSource.value.external!!.identity!!.serial)

        val bProbe = probe.next()
        c.connect(ConnectRequest("192.168.42.7", 9001)); runCurrent()
        assertEquals("A stays live while B is tested", LiveSourceKind.EXTERNAL, c.liveSource.value.kind)
        assertEquals(SourceTransition.Testing(ReceiverTarget("192.168.42.7", 9001)), c.liveSource.value.transition)

        bProbe.complete(TcpProbeResult.RECEIVING_NMEA); runCurrent()
        // Switched to B (adapter told to reconnect); the switchboard still holds A's last fix.
        assertSame(fa, liveFix.value)
        val s = c.liveSource.value
        assertEquals(LiveSourceKind.NONE, s.kind)
        assertNull("A's identity is cleared on the receiver change", s.external)
        assertEquals(SourceTransition.Connecting(ReceiverTarget("192.168.42.7", 9001)), s.transition)

        // Device GNSS before B produced anything.
        c.selectInternal(); liveFix.value = null; runCurrent()
        assertEquals(LiveSourceKind.NONE, c.liveSource.value.kind)
        assertNull(c.liveSource.value.external)
        liveFix.value = devFix(3); runCurrent()
        assertEquals(LiveSourceKind.DEVICE, c.liveSource.value.kind)
        assertNull(c.liveSource.value.transition)
    }

    @Test fun `switch to B - only a fix after B's connection is attributed to B`() = runTest {
        workingExternal()
        endpointRead("192.168.42.1", 9001)
        val c = controller()
        val fa = extFix(1)
        liveFix.value = fa; runCurrent()
        c.connect(ConnectRequest("192.168.42.7", 9001)); runCurrent()

        // The adapter reconnects: endpoint B read, link drops and comes back.
        endpointRead("192.168.42.7", 9001)
        link.value = ConnectionState.CONNECTING; runCurrent()
        link.value = ConnectionState.CONNECTED; runCurrent()
        assertEquals("A's held fix is still not B's", LiveSourceKind.NONE, c.liveSource.value.kind)
        assertEquals(SourceTransition.WaitingForPosition(ReceiverTarget("192.168.42.7", 9001)), c.liveSource.value.transition)

        val fb = extFix(2)
        liveFix.value = fb; runCurrent()
        assertEquals(LiveSourceKind.EXTERNAL, c.liveSource.value.kind)
        assertSame(fb, c.liveSource.value.fix)
        assertEquals(ReceiverTarget("192.168.42.7", 9001), c.liveSource.value.external!!.target)
        assertNull("A's report (other host) is not B's identity", c.liveSource.value.external!!.identity)
    }

    @Test fun `reconnecting shows a transition and the first fix after the reconnect restores the receiver`() = runTest {
        workingExternal()
        endpointRead("192.168.42.1", 9001)
        val c = controller()
        val f1 = extFix(1)
        liveFix.value = f1; runCurrent()
        link.value = ConnectionState.RECONNECTING; runCurrent()
        assertEquals(LiveSourceKind.NONE, c.liveSource.value.kind)
        assertEquals(SourceTransition.Reconnecting(ReceiverTarget("192.168.42.1", 9001)), c.liveSource.value.transition)
        endpointRead("192.168.42.1", 9001)
        link.value = ConnectionState.CONNECTED; runCurrent()
        assertEquals("the pre-drop fix is fenced", LiveSourceKind.NONE, c.liveSource.value.kind)
        liveFix.value = extFix(2); runCurrent()
        assertEquals(LiveSourceKind.EXTERNAL, c.liveSource.value.kind)
    }

    @Test fun `a failed connection keeps device GNSS live and reports the failure`() = runTest {
        val c = controller()
        liveFix.value = devFix(1)
        probe.next().complete(TcpProbeResult.CONNECT_FAILED)
        c.connect(ConnectRequest("192.168.42.7", 9001)); runCurrent()
        assertEquals(LiveSourceKind.DEVICE, c.liveSource.value.kind)
        assertEquals(SourceTransition.ConnectFailed(ReceiverTarget("192.168.42.7", 9001), ConnectError.Unreachable(9001)),
            c.liveSource.value.transition)
    }

    @Test fun `a source change during a capture needs confirmation and drops the old identity at once`() = runTest {
        workingExternal()
        endpointRead("192.168.42.1", 9001)
        deviceInfo.value = info("Reach RS4", serial = "SN-A")
        capture.value = true
        val c = controller()
        liveFix.value = extFix(1); runCurrent()
        assertEquals(ConnectStart.NEEDS_CAPTURE_CONFIRMATION, c.connect(ConnectRequest("192.168.42.7", 9001)))
        assertEquals("nothing changed without confirmation", LiveSourceKind.EXTERNAL, c.liveSource.value.kind)

        c.connect(ConnectRequest("192.168.42.7", 9001), confirmCaptureStop = true); runCurrent()
        assertEquals(ProviderChoice.EXTERNAL_TCP, provider.value)
        assertEquals(LiveSourceKind.NONE, c.liveSource.value.kind)
        assertNull(c.liveSource.value.external)
        assertNull(c.liveSource.value.fix)
    }
}
