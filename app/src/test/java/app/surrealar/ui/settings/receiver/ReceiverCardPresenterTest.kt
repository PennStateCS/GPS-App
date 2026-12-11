package app.surrealar.ui.settings.receiver

import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.receiver.selection.ConnectError
import app.surrealar.receiver.selection.ConnectionAttempt
import app.surrealar.receiver.selection.MismatchReason
import app.surrealar.receiver.selection.ProfileMismatch
import app.surrealar.receiver.selection.ReceiverTarget
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.ProfileOrigin
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.TARGET
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.connected
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.fix
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.rs4ProIdentity
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.sky
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverBattery
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverCardPresenterTest {

    private fun present(s: app.surrealar.receiver.selection.ReceiverSelectionState, f: io.github.pennstatecs.geokit.gnss.model.Fix? = null,
                        battery: ReceiverBattery? = null, caps: ReceiverCapabilities = ReceiverCapabilities.ALL) =
        ReceiverCardPresenter.present(s, f, sky(15, 20), battery, caps)

    @Test fun `tablet GNSS shows the device source, its fix and no receiver model`() {
        val m = present(ReceiverUiFixtures.internal, fix(Provider.INTERNAL, RtkStatus.SINGLE))
        assertFalse(m.external)
        assertEquals(CardConnection.DeviceGnss, m.connection)
        assertNull(m.modelLabel)
        assertNull(m.receiverName)
        assertEquals(CardFix.SINGLE, m.fix)
        assertEquals(15, m.satsUsed)
        assertEquals(20, m.satsVisible)
        assertNull("no battery for tablet GNSS", m.batteryPercent)
    }

    @Test fun `an external fix never shows as the tablet's and vice versa`() {
        assertNull(present(ReceiverUiFixtures.internal, fix(Provider.EXTERNAL_TCP)).fix)
        assertNull(present(connected(), fix(Provider.INTERNAL)).fix)
    }

    /**
     * A saved Bluetooth receiver (no TCP target). [active] = EXTERNAL_BT is the active provider; [btLink] = the real
     * Bluetooth adapter link state (forced DISCONNECTED when not active, as the BT adapter stops then).
     */
    private fun bluetooth(active: Boolean = true, btLink: ConnectionState = ConnectionState.CONNECTED) =
        app.surrealar.receiver.selection.ReceiverSelectionState(
            selectedSource = LocationSourceType.EXTERNAL,
            connType = app.surrealar.domain.model.ExternalConnectionType.BT,
            savedBtAddress = "AA:BB:CC:DD:EE:FF", savedBtName = "Reach RS2+",
            activeProvider = if (active) ProviderChoice.EXTERNAL_BT else ProviderChoice.INTERNAL,
            btLink = if (active) btLink else ConnectionState.DISCONNECTED,
        )

    @Test fun `a connected Bluetooth receiver shows its name, a BT fix and no TCP target or attempt line`() {
        val m = present(bluetooth(active = true, btLink = ConnectionState.CONNECTED), fix(Provider.EXTERNAL_BT, RtkStatus.FIX))
        assertTrue(m.external)
        assertEquals("Reach RS2+", m.receiverName)
        assertNull("Bluetooth has no host:port", m.target)
        assertEquals(CardConnection.Connected, m.connection)
        assertTrue(m.streaming)
        assertEquals(CardFix.FIX, m.fix)
        assertNull("no probe attempt line for Bluetooth", m.attemptLine)
        assertNull("no HTTP identity mismatch for Bluetooth", m.mismatch)
    }

    @Test fun `a saved Bluetooth receiver that is not active shows Selected and offers retry`() {
        val m = present(bluetooth(active = false))
        assertEquals(CardConnection.Selected, m.connection)
        assertFalse(m.streaming)
        assertNull(m.fix)
        assertTrue("retry offered when not connected", m.canRetry)
    }

    @Test fun `an active Bluetooth receiver whose link is not yet connected shows Connecting`() {
        val m = present(bluetooth(active = true, btLink = ConnectionState.CONNECTING), f = null)
        assertEquals(CardConnection.Connecting, m.connection)
        assertFalse(m.streaming)
    }

    @Test fun `an active Bluetooth receiver with a live link but no fix yet shows Connected, not streaming`() {
        val m = present(bluetooth(active = true, btLink = ConnectionState.CONNECTED), f = null)
        assertEquals(CardConnection.Connected, m.connection)
        assertFalse("link up but no position yet is not streaming", m.streaming)
        assertNull(m.fix)
    }

    @Test fun `an active Bluetooth receiver whose link dropped to reconnecting shows Reconnecting, never a misleading Connected`() {
        // §15/§2: a BT fix may still be momentarily present, but the real link is down — the card must not read
        // Connected or stream. The automatic reconnect is shown as its own Reconnecting state (not a first-connect
        // "Connecting"), matching the TCP path so the card and details chips read the same for either transport.
        val m = present(bluetooth(active = true, btLink = ConnectionState.RECONNECTING), fix(Provider.EXTERNAL_BT, RtkStatus.FIX))
        assertEquals(CardConnection.Reconnecting, m.connection)
        assertFalse(m.streaming)
    }

    @Test fun `an active Bluetooth receiver still making its first connection shows Connecting`() {
        val m = present(bluetooth(active = true, btLink = ConnectionState.CONNECTING), f = null)
        assertEquals(CardConnection.Connecting, m.connection)
        assertFalse(m.streaming)
    }

    @Test fun `an active Bluetooth link that is down or errored shows Unavailable and offers retry, never Connecting`() {
        // §2: consistent with the picker row status and the TCP card path — a down/errored active link is Unavailable,
        // not a misleading "Connecting". (The reconnect adapter normally shows RECONNECTING; ERROR/DISCONNECTED are the
        // down states.)
        for (down in listOf(ConnectionState.ERROR, ConnectionState.DISCONNECTED, ConnectionState.CANCELLED)) {
            val m = present(bluetooth(active = true, btLink = down), fix(Provider.EXTERNAL_BT, RtkStatus.FIX))
            assertEquals("btLink=$down", CardConnection.Unavailable, m.connection)
            assertFalse("btLink=$down", m.streaming)
            assertNull("no live fix while unavailable (btLink=$down)", m.fix)
            assertTrue("retry offered while unavailable (btLink=$down)", m.canRetry)
        }
    }

    @Test fun `a Bluetooth receiver with no confirmed model is unconfirmed and its model origin is unknown`() {
        val m = present(bluetooth(active = true, btLink = ConnectionState.CONNECTED), fix(Provider.EXTERNAL_BT, RtkStatus.FIX))
        assertTrue("BT can't self-identify; the model is not confirmed for this device", m.btModelUnconfirmed)
        assertEquals("the assumed profile is never presented as known", ValueOrigin.UNKNOWN, m.modelOrigin)
        assertEquals("the assumed profile label is still shown", "Emlid Reach RS2+", m.modelLabel)
    }

    @Test fun `a Bluetooth receiver whose model was confirmed for this device is not unconfirmed`() {
        val s = bluetooth().copy(btDeviceProfiles = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey))
        val m = present(s, fix(Provider.EXTERNAL_BT, RtkStatus.FIX))
        assertFalse(m.btModelUnconfirmed)
        assertEquals("the user confirmed this model for this device", ValueOrigin.SET_BY_USER, m.modelOrigin)
    }

    @Test fun `a per-device model recorded for a different profile than the active one is still unconfirmed`() {
        val s = bluetooth().copy(profile = ExternalReceiverProfile.REACH_RS4,
            btDeviceProfiles = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS2_PLUS.prefKey))
        assertTrue(present(s).btModelUnconfirmed)
    }

    @Test fun `TCP and tablet never show the Bluetooth model-unconfirmed warning`() {
        assertFalse(present(connected()).btModelUnconfirmed)
        assertFalse(present(ReceiverUiFixtures.internal).btModelUnconfirmed)
    }

    /** The saved receiver selected but not streaming (Retry / automatic reconnect / first connect). */
    private fun savedNotStreaming() = connected().copy(activeProvider = ProviderChoice.INTERNAL, link = ConnectionState.DISCONNECTED)

    @Test fun `testing and switching the saved receiver while it is not streaming show Testing and Connecting`() {
        val s = savedNotStreaming().copy(attempt = ConnectionAttempt.Testing(1, TARGET, null))
        assertEquals(CardConnection.Testing, present(s).connection)
        assertNull("the chip says it; no separate line", present(s).attemptLine)
        assertTrue(present(s).busy)
        val sw = savedNotStreaming().copy(attempt = ConnectionAttempt.Switching(1, TARGET))
        assertEquals(CardConnection.Connecting, present(sw).connection)
        assertNull(present(sw).attemptLine)
        val first = ReceiverUiFixtures.internal.copy(selectedSource = LocationSourceType.EXTERNAL,
            attempt = ConnectionAttempt.Testing(1, TARGET, null))
        assertEquals("nothing saved yet: the first test is the chip state", CardConnection.Testing, present(first).connection)
    }

    @Test fun `A connected while B is tested keeps A on the chips and shows B as a separate line`() {
        val b = ReceiverTarget("192.168.42.7", 9001)
        val s = connected(ExternalReceiverProfile.REACH_RS4_PRO, ProfileOrigin.RECEIVER, rs4ProIdentity())
            .copy(attempt = ConnectionAttempt.Testing(5, b, null))
        val m = present(s, fix(rtk = RtkStatus.FIX))
        assertEquals("chip = the active link (A)", CardConnection.Connected, m.connection)
        assertEquals(CardAttempt.Testing(b), m.attemptLine)
        assertEquals("A's fix stays", CardFix.FIX, m.fix)
        assertEquals("A's satellites stay", 15, m.satsUsed)
        assertEquals("Reach RS4 Pro base", m.receiverName)
        assertTrue(m.busy)
        assertFalse(m.canRetry)

        val sw = present(s.copy(attempt = ConnectionAttempt.Switching(5, b)), fix())
        assertEquals(CardConnection.Connected, sw.connection)
        assertEquals(CardAttempt.Connecting(b), sw.attemptLine)

        val failed = present(s.copy(attempt = ConnectionAttempt.Failed(5, b, ConnectError.CaptureStarted)), fix())
        assertEquals(CardConnection.Connected, failed.connection)
        assertEquals(CardAttempt.Failed(b, ConnectError.CaptureStarted, keepsCurrent = true), failed.attemptLine)
    }

    @Test fun `tablet GNSS while a receiver is tested stays Active with the test as a line`() {
        val s = ReceiverUiFixtures.internal.copy(attempt = ConnectionAttempt.Testing(1, TARGET, null))
        val m = present(s, fix(Provider.INTERNAL, RtkStatus.SINGLE))
        assertEquals(CardConnection.DeviceGnss, m.connection)
        assertEquals(CardAttempt.Testing(TARGET), m.attemptLine)
        assertEquals(CardFix.SINGLE, m.fix)
        val failed = present(ReceiverUiFixtures.internal.copy(attempt = ConnectionAttempt.Failed(1, TARGET, ConnectError.Unreachable(9001))))
        assertEquals(CardAttempt.Failed(TARGET, ConnectError.Unreachable(9001), keepsCurrent = true), failed.attemptLine)
    }

    @Test fun `connected with a verified model shows it as reported by the receiver`() {
        val m = present(connected(ExternalReceiverProfile.REACH_RS4_PRO, ProfileOrigin.RECEIVER, rs4ProIdentity()),
            fix(rtk = RtkStatus.FIX), ReceiverBattery(76, true))
        assertEquals(CardConnection.Connected, m.connection)
        assertEquals("Emlid Reach RS4 Pro", m.modelLabel)
        assertEquals(ValueOrigin.REPORTED, m.modelOrigin)
        assertEquals("Reach RS4 Pro base", m.receiverName)
        assertEquals(CardFix.FIX, m.fix)
        assertEquals(76, m.batteryPercent)
        assertTrue(m.batteryCharging)
    }

    @Test fun `an unverified profile is labelled set by you, default or earlier report`() {
        assertEquals(ValueOrigin.SET_BY_USER, present(connected(origin = ProfileOrigin.USER)).modelOrigin)
        assertEquals(ValueOrigin.DEFAULT, present(connected(origin = ProfileOrigin.DEFAULT)).modelOrigin)
        assertEquals(ValueOrigin.EARLIER_REPORT, present(connected(origin = ProfileOrigin.RECEIVER)).modelOrigin)
        val m = present(connected(origin = ProfileOrigin.USER))
        assertEquals("Emlid Reach RS2+", m.modelLabel)
        assertEquals("host is the name when nothing else is known", TARGET.host, m.receiverName)
    }

    @Test fun `battery shows only when the capabilities report one`() {
        assertNull(present(connected(), battery = ReceiverBattery(50, false), caps = ReceiverCapabilities.NONE).batteryPercent)
        assertNull(present(connected(), battery = null).batteryPercent)
    }

    @Test fun `a failed test of the saved receiver is the chip state and offers Retry`() {
        val s = connected().copy(activeProvider = ProviderChoice.INTERNAL, link = ConnectionState.DISCONNECTED,
            attempt = ConnectionAttempt.Failed(3, TARGET, ConnectError.NoData(9001)))
        val m = present(s)
        assertEquals(CardConnection.Failed(ConnectError.NoData(9001)), m.connection)
        assertTrue(m.canRetry)
        assertNull(m.failedSwitch)
    }

    @Test fun `a failed switch to another receiver keeps the current one and shows a note`() {
        val s = connected().copy(attempt = ConnectionAttempt.Failed(4, ReceiverTarget("10.0.0.9", 9001), ConnectError.Unreachable(9001)))
        val m = present(s, fix())
        assertEquals(CardConnection.Connected, m.connection)
        assertEquals(ReceiverTarget("10.0.0.9", 9001), m.failedSwitch?.target)
        assertTrue("the current receiver keeps streaming", m.failedSwitch!!.keepsCurrent)
        assertFalse(m.canRetry)
    }

    @Test fun `reconnecting and unavailable link states`() {
        assertEquals(CardConnection.Reconnecting, present(connected().copy(link = ConnectionState.RECONNECTING)).connection)
        val m = present(connected().copy(link = ConnectionState.ERROR))
        assertEquals(CardConnection.Unavailable, m.connection)
        assertTrue(m.canRetry)
        assertNull("no live fix while unavailable", present(connected().copy(link = ConnectionState.ERROR), fix()).fix)
    }

    @Test fun `the mismatch is passed to the banner for an external receiver only`() {
        val mm = ProfileMismatch(TARGET.host, "Reach RS4 Pro", ExternalReceiverProfile.REACH_RS4_PRO,
            ExternalReceiverProfile.REACH_RS2_PLUS, MismatchReason.PROFILE_SET_BY_USER)
        assertEquals(mm, present(connected().copy(mismatch = mm)).mismatch)
        assertNull(present(ReceiverUiFixtures.internal.copy(mismatch = mm, selectedSource = LocationSourceType.INTERNAL)).mismatch)
    }

    @Test fun `only end states are announced and a Reconnecting flap back to Connected is not`() {
        var last: CardConnection? = CardConnection.Connected
        val spoken = mutableListOf<CardConnection>()
        for (c in listOf(CardConnection.Reconnecting, CardConnection.Connected, CardConnection.Reconnecting, CardConnection.Connected,
                CardConnection.Testing, CardConnection.Unavailable, CardConnection.Unavailable, CardConnection.Connecting,
                CardConnection.Connected, CardConnection.Failed(ConnectError.NoData(9001)))) {
            if (ReceiverCardBinder.isEndState(c)) {
                if (ReceiverCardBinder.shouldAnnounce(last, c)) spoken += c
                last = c
            }
        }
        assertEquals(listOf(CardConnection.Unavailable, CardConnection.Connected, CardConnection.Failed(ConnectError.NoData(9001))), spoken)
    }

    @Test fun `a saved receiver with no connection running is only Selected (not Unavailable, not Connected) and offers Retry`() {
        val m = present(connected().copy(activeProvider = ProviderChoice.INTERNAL, link = null))
        assertEquals(CardConnection.Selected, m.connection)
        assertTrue(m.canRetry)
        assertFalse(ReceiverCardBinder.isEndState(CardConnection.Selected))
    }

    @Test fun `streaming only when connected AND a live position from the receiver arrives`() {
        assertTrue(present(connected(), fix()).streaming)
        assertFalse("connected, no position", present(connected(), null).streaming)
        assertFalse("tablet fix is not the receiver's", present(connected(), fix(Provider.INTERNAL)).streaming)
        assertFalse("reconnecting", present(connected().copy(link = ConnectionState.RECONNECTING), fix()).streaming)
    }

    @Test fun `a profile is never presented as a confirmed model`() {
        assertEquals(ValueOrigin.SET_BY_USER, present(connected(origin = ProfileOrigin.USER)).modelOrigin)
        assertEquals(ValueOrigin.DEFAULT, present(connected(origin = ProfileOrigin.DEFAULT)).modelOrigin)
        assertEquals(ValueOrigin.EARLIER_REPORT, present(connected(origin = ProfileOrigin.RECEIVER)).modelOrigin)
        assertEquals(ValueOrigin.REPORTED,
            present(connected(ExternalReceiverProfile.REACH_RS4_PRO, ProfileOrigin.RECEIVER, rs4ProIdentity())).modelOrigin)
    }

    @Test fun `a selection that could not be saved is surfaced on the card (review M1)`() {
        val m = present(ReceiverUiFixtures.internal.copy(selectionSaveError = "Tablet GNSS is in use, but the choice could not be saved."))
        assertEquals("Tablet GNSS is in use, but the choice could not be saved.", m.selectionSaveError)
        assertEquals(null, present(ReceiverUiFixtures.internal).selectionSaveError)
    }
}
