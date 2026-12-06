package app.surrealar.ui.settings.receiver

import android.app.Application
import android.content.Context
import app.surrealar.R
import app.surrealar.domain.model.ExternalConnectionType
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.settings.GnssReceiverSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import app.surrealar.receiver.selection.ReceiverSelectionState
import app.surrealar.settings.model.CompensatedOutputSetting
import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.settings.model.ProfileOrigin
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures.fix
import io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.receiver.ReceiverCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [ReceiverDetailsPresenter] over Bluetooth: NMEA-derived rows (fix quality, correction age) must populate on the
 * Bluetooth transport, while HTTP-only rows (battery, corrections, baseline) stay "Not reported" (no Emlid HTTP over
 * RFCOMM), and an unconfirmed model's Profile / phase-centre-offset rows read honestly (never "earlier report"/Default).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReceiverDetailsPresenterTest {

    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    private fun bt(
        profile: ExternalReceiverProfile = ExternalReceiverProfile.REACH_RS4_PRO,
        origin: ProfileOrigin = ProfileOrigin.RECEIVER,
        btDeviceProfiles: Map<String, String> = emptyMap(),
        active: Boolean = true,
    ) = ReceiverSelectionState(
        selectedSource = LocationSourceType.EXTERNAL,
        connType = ExternalConnectionType.BT,
        savedBtAddress = "AA:BB:CC:DD:EE:FF", savedBtName = "Reach",
        btDeviceProfiles = btDeviceProfiles,
        profile = profile, profileOrigin = origin,
        activeProvider = if (active) ProviderChoice.EXTERNAL_BT else ProviderChoice.INTERNAL,
        btLink = if (active) ConnectionState.CONNECTED else ConnectionState.DISCONNECTED,
    )

    private fun inputs(s: ReceiverSelectionState, f: io.github.pennstatecs.geokit.gnss.model.Fix?) = DetailsInputs(
        state = s, deviceInfo = null, battery = null, corrections = null,
        capabilities = ReceiverCapabilities.ALL, fix = f,
        coordinates = CoordinateSystemSettings(), receiverSettings = GnssReceiverSettings(),
        compensated = CompensatedOutputSetting.DEFAULT, nmeaLinesPerSecond = 22.0,
    )

    private fun List<DetailSection>.row(label: Int): DetailRow =
        flatMap { it.rows }.first { it.label == label }

    @Test fun `over Bluetooth the NMEA-derived rows populate while streaming`() {
        val rows = ReceiverDetailsPresenter.sections(ctx, inputs(bt(), fix(Provider.EXTERNAL_BT, RtkStatus.FLOAT, diffAge = 2.0)))
        val fixQ = rows.row(R.string.details_fix_quality)
        assertEquals("fix quality is reported from the live BT NMEA stream", ValueOrigin.REPORTED, fixQ.origin)
        assertNotEquals(ctx.getString(R.string.receiver_fix_waiting), fixQ.value)
        assertEquals("correction age from NMEA differential age", ValueOrigin.REPORTED, rows.row(R.string.details_correction_age).origin)
        assertEquals("NMEA rate always shown", ctx.getString(R.string.details_nmea_rate_value, 22.0), rows.row(R.string.details_nmea_rate).value)
    }

    @Test fun `over Bluetooth the HTTP-only rows stay not reported`() {
        val notReported = ctx.getString(R.string.details_not_reported)
        val rows = ReceiverDetailsPresenter.sections(ctx, inputs(bt(), fix(Provider.EXTERNAL_BT, RtkStatus.FIX)))
        // Battery / corrections / baseline need the Emlid HTTP channel a BT-only receiver has no equivalent for.
        assertEquals(ValueOrigin.UNKNOWN, rows.row(R.string.details_battery).origin)
        assertEquals(notReported, rows.row(R.string.details_battery).value)
        assertEquals(ValueOrigin.UNKNOWN, rows.row(R.string.details_corrections).origin)
        assertEquals(ValueOrigin.UNKNOWN, rows.row(R.string.details_baseline).origin)
    }

    @Test fun `an unconfirmed Bluetooth model never claims the Profile or offset is known`() {
        val rows = ReceiverDetailsPresenter.sections(ctx, inputs(bt(), fix(Provider.EXTERNAL_BT, RtkStatus.FIX)))
        // profile RS4 Pro was only inherited; over an unidentified BT device it must read Unknown, not "earlier report".
        assertEquals(ValueOrigin.UNKNOWN, rows.row(R.string.details_profile).origin)
        assertEquals("the 0.095 m offset is an assumption until the model is confirmed",
            ValueOrigin.UNKNOWN, rows.row(R.string.details_pco).origin)
    }

    @Test fun `a confirmed Bluetooth model shows the Profile as set by the user`() {
        val s = bt(profile = ExternalReceiverProfile.REACH_RS4, origin = ProfileOrigin.USER,
            btDeviceProfiles = mapOf("aa:bb:cc:dd:ee:ff" to ExternalReceiverProfile.REACH_RS4.prefKey))
        val rows = ReceiverDetailsPresenter.sections(ctx, inputs(s, fix(Provider.EXTERNAL_BT, RtkStatus.FIX)))
        assertEquals(ValueOrigin.SET_BY_USER, rows.row(R.string.details_profile).origin)
        // A profile offset the user confirmed is Default (its own provenance), not Unknown.
        assertEquals(ValueOrigin.DEFAULT, rows.row(R.string.details_pco).origin)
    }

    @Test fun `the troubleshooting link row is Bluetooth-aware`() {
        val connected = ReceiverDetailsPresenter.sections(ctx, inputs(bt(active = true), fix(Provider.EXTERNAL_BT, RtkStatus.FIX)))
            .row(R.string.details_link).value
        assertEquals(ctx.getString(R.string.receiver_state_connected), connected)
        // Saved but not active reads Selected, not a TCP-only misreading.
        val selected = ReceiverDetailsPresenter.sections(ctx, inputs(bt(active = false), null))
            .row(R.string.details_link).value
        assertEquals(ctx.getString(R.string.receiver_state_selected), selected)
    }
}
