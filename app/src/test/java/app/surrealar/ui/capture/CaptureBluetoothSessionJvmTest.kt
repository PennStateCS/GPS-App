package app.surrealar.ui.capture

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.repository.SettingsRepository
import app.surrealar.domain.usecase.CaptureCoordinateUseCase
import app.surrealar.domain.usecase.FakeCoordinateRepository
import app.surrealar.domain.usecase.ValidateCoordinateForSaveUseCase
import app.surrealar.gnss.bus.FixSwitchboard
import app.surrealar.gnss.settings.GnssReceiverSettings
import app.surrealar.gnss.source.ReceiverFeedDatum
import app.surrealar.gnss.source.SourceSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.receiver.tilt.TiltTestNmea
import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.ReceiverDatum
import app.surrealar.util.diagnostics.CaptureInterruptions
import io.github.pennstatecs.geokit.gnss.capture.AveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.mockito.Mockito

/**
 * Bluetooth capture-session integrity (plain JVM, RS2+ so no tilt rules):
 * - §6 a capture is bound to ONE external transport — a fix from the other transport (TCP into a Bluetooth occupation)
 *   is never averaged in and, after epochs are averaged, stops the occupation;
 * - §6 switching to a different paired Bluetooth receiver (MAC) mid-occupation stops it (the host/port watch's sibling);
 * - §5 an unconfirmed Bluetooth model requires an explicit acknowledgment before the completed capture is saved, and a
 *   confirmed model saves without one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CaptureBluetoothSessionJvmTest {

    private val fixes = MutableSharedFlow<Fix>(replay = 1, extraBufferCapacity = 64)
    private val sourceSettings = SourceSettings(MutableStateFlow(ProviderChoice.EXTERNAL_BT), MutableStateFlow(emptyList()), MutableStateFlow(null))
    private val repo = FakeCoordinateRepository()
    private val feedDatum = ReceiverFeedDatum(MutableStateFlow(ReceiverDatum.ITRF2014))
    private val btAddress = MutableStateFlow<String?>("AA:BB:CC:DD:EE:FF")
    private val btProfiles = MutableStateFlow<Map<String, String>>(emptyMap())
    private var sod = 61_200.0

    @Before fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        CaptureInterruptions.reset()
    }

    @After fun tearDown() = Dispatchers.resetMain()

    private fun settings(): SettingsRepository = Mockito.mock(SettingsRepository::class.java).also {
        Mockito.`when`(it.coordinateSystemSettings).thenReturn(MutableStateFlow(CoordinateSystemSettings(externalReceiverDatum = ReceiverDatum.ITRF2014)))
        Mockito.`when`(it.externalReceiverProfile).thenReturn(MutableStateFlow(ExternalReceiverProfile.REACH_RS2_PLUS))
        Mockito.`when`(it.locationSource).thenReturn(flowOf(LocationSourceType.EXTERNAL))
        Mockito.`when`(it.externalConnType).thenReturn(MutableStateFlow(ExternalConnectionType.BT))
        Mockito.`when`(it.externalBtAddress).thenReturn(btAddress)
        Mockito.`when`(it.externalBtName).thenReturn(flowOf("Reach"))
        Mockito.`when`(it.externalBtProfiles).thenReturn(btProfiles)
        Mockito.`when`(it.gnssReceiverSettings).thenReturn(MutableStateFlow(GnssReceiverSettings(poleHeightM = 1.8, internalAntennaHeightM = 0.5)))
    }

    private fun vm() = CaptureViewModel(
        fixSwitchboard = Mockito.mock(FixSwitchboard::class.java).also { Mockito.`when`(it.fixes).thenReturn(fixes) },
        captureCoordinate = CaptureCoordinateUseCase(repo, ValidateCoordinateForSaveUseCase()),
        sourceSettings = sourceSettings,
        settingsRepository = settings(),
        feedDatum = feedDatum,
    )

    private fun policy(minSamples: Int) = AveragingPolicy(
        minDurationSec = 0, maxDurationSec = 100, minSamples = minSamples,
        requiredMinStatus = RtkStatus.FIX, maxFixAgeSec = 30, maxDiffAgeSec = 30,
    )

    private suspend fun epoch(provider: Provider = Provider.EXTERNAL_BT) {
        sod += 0.2
        fixes.emit(feedDatum.normalise(TiltTestNmea.fix(sod, provider = provider)))
    }

    private fun completed(vm: CaptureViewModel) =
        (vm.state.value as? ObservationSession.State.Complete)?.takeIf { it.requirementsMet } != null

    // ── §6 one transport per capture ───────────────────────────────────────────

    @Test fun bluetoothAveragedCapture_completesAndSaves() = runBlocking {
        val vm = vm()
        btProfiles.value = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey)   // confirmed
        vm.start(policy(2))
        repeat(2) { epoch(Provider.EXTERNAL_BT) }
        assertTrue(completed(vm))
        vm.save("B", null, 0, "ic_pin")
        assertEquals("a confirmed Bluetooth model saves without acknowledgment", 1, repo.store.size)
    }

    @Test fun tcpFix_intoBluetoothOccupation_afterAveraging_stops_andNeverMixes() = runBlocking {
        val vm = vm()
        btProfiles.value = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey)
        vm.start(policy(5))
        repeat(2) { epoch(Provider.EXTERNAL_BT) }   // bound to Bluetooth
        val before = (vm.state.value as? ObservationSession.State.Capturing)?.samples
        epoch(Provider.EXTERNAL_TCP)                 // the OTHER transport appears
        assertEquals("a TCP fix never enters a Bluetooth occupation", ObservationSession.State.Idle, vm.state.value)
        assertEquals(CaptureViewModel.SOURCE_CHANGED_MESSAGE, vm.interruption.value)
        assertEquals(1, CaptureInterruptions.snapshot().counts[CaptureViewModel.INTERRUPT_SOURCE])
        assertEquals("exactly the Bluetooth epochs were collected before the stop", 2, before)
        vm.save("X", null, 0, "ic_pin")
        assertTrue("an interrupted capture is never saved", repo.store.isEmpty())
    }

    // ── §6 two Bluetooth receivers ──────────────────────────────────────────────

    @Test fun bluetoothAddressChange_midOccupation_stops() = runBlocking {
        val vm = vm()
        btProfiles.value = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey)
        vm.start(policy(5))
        repeat(2) { epoch(Provider.EXTERNAL_BT) }
        btAddress.value = "11:22:33:44:55:66"        // switched to a different paired receiver
        assertEquals(CaptureViewModel.RECEIVER_CHANGED_MESSAGE, vm.interruption.value)
        assertEquals(ObservationSession.State.Idle, vm.state.value)
        assertEquals(1, CaptureInterruptions.snapshot().counts[CaptureViewModel.INTERRUPT_RECEIVER])
        vm.save("X", null, 0, "ic_pin")
        assertTrue(repo.store.isEmpty())
    }

    // ── §5 unconfirmed model acknowledgment ─────────────────────────────────────

    @Test fun unconfirmedBluetoothModel_blocksSaveUntilAcknowledged() = runBlocking {
        val vm = vm()
        btProfiles.value = emptyMap()                // no per-MAC confirmation → unconfirmed
        vm.start(policy(2))
        repeat(2) { epoch(Provider.EXTERNAL_BT) }
        assertTrue(completed(vm))
        assertTrue("an unconfirmed model needs acknowledgment", vm.modelAcknowledgmentNeeded())

        vm.save("U", null, 0, "ic_pin")
        assertTrue("save is blocked until acknowledged", repo.store.isEmpty())
        assertEquals(CaptureViewModel.MODEL_ACK_REQUIRED_ERROR, vm.saveError.value)

        vm.acknowledgeUnconfirmedModel()
        assertNull(vm.saveError.value)
        vm.save("U", null, 0, "ic_pin")
        assertEquals("saves with the default offset once acknowledged", 1, repo.store.size)
    }

    @Test fun confirmedBluetoothModel_needsNoAcknowledgment() = runBlocking {
        val vm = vm()
        btProfiles.value = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey)
        vm.start(policy(2))
        repeat(2) { epoch(Provider.EXTERNAL_BT) }
        assertTrue(completed(vm))
        assertFalse("a confirmed model never needs the acknowledgment", vm.modelAcknowledgmentNeeded())
    }
}
