package app.surrealar.ui.settings.receiver

import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.receiver.selection.ConnectError
import app.surrealar.receiver.selection.ConnectionAttempt
import app.surrealar.receiver.selection.NetworkScanState
import app.surrealar.receiver.selection.ReceiverSelectionState
import app.surrealar.receiver.selection.ReceiverTarget
import app.surrealar.receiver.selection.ScannedReceiver
import app.surrealar.receiver.EmlidDiscovery
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.RecentReceiver
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.TARGET
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.connected
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverPickerRowsTest {

    private val saved = RecentReceiver(TARGET.host, TARGET.port, "reach_rs4", "Base", "Reach RS4", "SN1", "34.7", 5_000L)
    private val other = RecentReceiver("192.168.42.9", 9001, "generic_nmea_tcp", null, lastConnectedMs = 1_000L)
    private val BT_ADDR = "AA:BB:CC:DD:EE:FF"

    private fun btState(address: String = BT_ADDR, btLink: ConnectionState? = ConnectionState.CONNECTED) =
        ReceiverSelectionState(
            selectedSource = LocationSourceType.EXTERNAL,
            connType = ExternalConnectionType.BT,
            savedBtAddress = address,
            savedBtName = "Reach RS4",
            activeProvider = ProviderChoice.EXTERNAL_BT,
            btLink = btLink,
        )

    @Test fun `sections in order with tablet in use for device GNSS`() {
        val items = ReceiverPickerRows.build(ReceiverUiFixtures.internal)
        assertEquals(PickerItem.Header(PickerItem.Section.TABLET), items[0])
        assertEquals(PickerItem.Tablet(PickerRowStatus.InUse), items[1])
        assertEquals(PickerItem.Header(PickerItem.Section.EXTERNAL), items[2])
        assertEquals(PickerItem.TransportTabs(PickerTransport.TCP, null), items[3])
        assertEquals(PickerItem.Header(PickerItem.Section.NETWORK), items[4])
        assertTrue(items[5] is PickerItem.Scan)
        assertEquals(PickerItem.Header(PickerItem.Section.RECENT), items[6])
        assertEquals(PickerItem.RecentEmpty, items[7])
        assertEquals(PickerItem.Manual, items.last())
    }

    @Test fun `the bluetooth tab replaces the network and recent lists with the bluetooth section`() {
        val items = ReceiverPickerRows.build(ReceiverUiFixtures.internal, PickerTransport.BLUETOOTH)
        assertEquals(PickerItem.Header(PickerItem.Section.TABLET), items[0])
        assertEquals(PickerItem.Tablet(PickerRowStatus.InUse), items[1])
        assertEquals(PickerItem.Header(PickerItem.Section.EXTERNAL), items[2])
        assertEquals(PickerItem.TransportTabs(PickerTransport.BLUETOOTH, null), items[3])
        assertEquals(PickerItem.BluetoothSection, items[4])
        assertEquals(5, items.size)
        assertTrue("no TCP rows on the Bluetooth tab",
            items.none { it is PickerItem.Scan || it is PickerItem.Scanned || it is PickerItem.Recent || it == PickerItem.Manual })
    }

    @Test fun `initialTransport follows the saved external transport`() {
        assertEquals(PickerTransport.TCP, ReceiverPickerRows.initialTransport(ReceiverUiFixtures.internal))
        assertEquals("TCP receiver saved", PickerTransport.TCP, ReceiverPickerRows.initialTransport(connected()))
        assertEquals("BT receiver saved", PickerTransport.BLUETOOTH, ReceiverPickerRows.initialTransport(btState()))
    }

    @Test fun `connectedTransport marks only the transport whose link is actually up`() {
        assertNull(ReceiverPickerRows.connectedTransport(ReceiverUiFixtures.internal))
        assertEquals(PickerTransport.TCP, ReceiverPickerRows.connectedTransport(connected()))
        assertNull("TCP selected but link down",
            ReceiverPickerRows.connectedTransport(connected().copy(link = ConnectionState.ERROR)))
        assertEquals(PickerTransport.BLUETOOTH, ReceiverPickerRows.connectedTransport(btState()))
        assertNull("BT selected but still connecting",
            ReceiverPickerRows.connectedTransport(btState(btLink = ConnectionState.CONNECTING)))
    }

    @Test fun `btStatus is shown only for the saved bluetooth receiver and reflects the real link`() {
        val bt = btState()
        assertEquals(PickerRowStatus.Connected, ReceiverPickerRows.btStatus(bt, BT_ADDR))
        assertEquals(PickerRowStatus.Connected, ReceiverPickerRows.btStatus(bt, BT_ADDR.lowercase()))
        assertEquals(PickerRowStatus.Connecting,
            ReceiverPickerRows.btStatus(bt.copy(btLink = ConnectionState.CONNECTING), BT_ADDR))
        assertEquals(PickerRowStatus.Reconnecting,
            ReceiverPickerRows.btStatus(bt.copy(btLink = ConnectionState.RECONNECTING), BT_ADDR))
        assertEquals("link error", PickerRowStatus.Unavailable,
            ReceiverPickerRows.btStatus(bt.copy(btLink = ConnectionState.ERROR), BT_ADDR))
        assertEquals("disconnected", PickerRowStatus.Unavailable,
            ReceiverPickerRows.btStatus(bt.copy(btLink = ConnectionState.DISCONNECTED), BT_ADDR))
        assertEquals("EXTERNAL_BT not active (startup)", PickerRowStatus.Selected,
            ReceiverPickerRows.btStatus(bt.copy(activeProvider = ProviderChoice.INTERNAL, btLink = null), BT_ADDR))
        assertNull("a different paired device", ReceiverPickerRows.btStatus(bt, "11:22:33:44:55:66"))
        assertNull("no address", ReceiverPickerRows.btStatus(bt, null))
        assertNull("saved transport is TCP, not BT", ReceiverPickerRows.btStatus(connected(), BT_ADDR))
    }

    @Test fun `recent rows show connected, testing, failed and not found in the last scan`() {
        val scan = NetworkScanState.Done(listOf(ScannedReceiver(TARGET.host, 9001, "Reach", EmlidDiscovery.UNCONFIRMED_MODEL_LABEL)), 9_000L)
        val s = connected().copy(recent = listOf(saved, other), scan = scan)
        val recent = ReceiverPickerRows.build(s).filterIsInstance<PickerItem.Recent>()
        assertEquals(PickerRowStatus.Connected, recent[0].status)
        assertEquals(ExternalReceiverProfile.REACH_RS4, recent[0].profile)
        assertEquals(PickerRowStatus.NotFoundInScan, recent[1].status)
        assertNull("tablet not active while external", ReceiverPickerRows.build(s).filterIsInstance<PickerItem.Tablet>().single().status)

        val testing = s.copy(attempt = ConnectionAttempt.Testing(2, ReceiverTarget("192.168.42.9", 9001), null))
        assertEquals(PickerRowStatus.Testing, ReceiverPickerRows.build(testing).filterIsInstance<PickerItem.Recent>()[1].status)
        val failed = s.copy(attempt = ConnectionAttempt.Failed(2, ReceiverTarget("192.168.42.9", 9001), ConnectError.Unreachable(9001)))
        assertEquals(PickerRowStatus.Failed(ConnectError.Unreachable(9001)),
            ReceiverPickerRows.build(failed).filterIsInstance<PickerItem.Recent>()[1].status)
    }

    @Test fun `the saved receiver is never Connected just because it is the saved target`() {
        fun savedStatus(s: app.surrealar.receiver.selection.ReceiverSelectionState) =
            ReceiverPickerRows.build(s.copy(recent = listOf(saved))).filterIsInstance<PickerItem.Recent>().single().status
        val c = connected()
        assertEquals(PickerRowStatus.Connected, savedStatus(c))
        assertEquals(PickerRowStatus.Connecting,
            savedStatus(c.copy(link = io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState.CONNECTING)))
        assertEquals(PickerRowStatus.Reconnecting,
            savedStatus(c.copy(link = io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState.RECONNECTING)))
        assertEquals("link down", PickerRowStatus.Unavailable,
            savedStatus(c.copy(link = io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState.ERROR)))
        assertEquals("disconnected", PickerRowStatus.Unavailable,
            savedStatus(c.copy(link = io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState.DISCONNECTED)))
        assertEquals("adapter not running (startup)", PickerRowStatus.Selected,
            savedStatus(c.copy(activeProvider = app.surrealar.gnss.source.SourceSettings.ProviderChoice.INTERNAL, link = null)))
    }

    @Test fun `scan results are listed with the unconfirmed-model label`() {
        val r = ScannedReceiver("192.168.42.30", 9001, "Reach", EmlidDiscovery.UNCONFIRMED_MODEL_LABEL)
        val items = ReceiverPickerRows.build(connected().copy(scan = NetworkScanState.Done(listOf(r), 1L)))
        val scanned = items.filterIsInstance<PickerItem.Scanned>().single()
        assertEquals(EmlidDiscovery.UNCONFIRMED_MODEL_LABEL, scanned.receiver.description)
        assertNull(scanned.status)
    }

    @Test fun `scanning starts on open only for an Emlid profile`() {
        assertTrue(ReceiverPickerRows.autoScan(connected(ExternalReceiverProfile.REACH_RS2_PLUS)))
        assertFalse(ReceiverPickerRows.autoScan(connected(ExternalReceiverProfile.GENERIC_NMEA_TCP)))
    }

    @Test fun `the short Bluetooth address exposes only the last two octets`() {
        assertEquals("…EE:FF", ReceiverPickerRows.shortBtAddress("AA:BB:CC:DD:EE:FF"))
        assertEquals("…EE:FF", ReceiverPickerRows.shortBtAddress("DD:EE:FF"))
        assertEquals("a value with no octets is returned unchanged", "unknown", ReceiverPickerRows.shortBtAddress("unknown"))
    }

    @Test fun `a Bluetooth row subtitle is the confirmed model or Paired, never the full MAC, with a suffix only to disambiguate`() {
        // Confirmed model wins; nothing is disambiguated when the name is unique.
        assertEquals("Emlid Reach RS2+",
            ReceiverPickerRows.btRowSubtitle("Emlid Reach RS2+", "Paired", BT_ADDR, disambiguate = false))
        // No confirmed model: a plain "Paired" label, not the address.
        assertEquals("Paired", ReceiverPickerRows.btRowSubtitle(null, "Paired", BT_ADDR, disambiguate = false))
        assertEquals("Paired", ReceiverPickerRows.btRowSubtitle("  ", "Paired", BT_ADDR, disambiguate = false))
        // Same-named devices get only a short masked suffix (never the full MAC).
        assertEquals("Paired · …EE:FF", ReceiverPickerRows.btRowSubtitle(null, "Paired", BT_ADDR, disambiguate = true))
        assertEquals("Emlid Reach RS2+ · …EE:FF",
            ReceiverPickerRows.btRowSubtitle("Emlid Reach RS2+", "Paired", BT_ADDR, disambiguate = true))
        assertFalse("the full MAC is never shown",
            ReceiverPickerRows.btRowSubtitle(null, "Paired", BT_ADDR, disambiguate = true).contains("AA:BB"))
    }
}
