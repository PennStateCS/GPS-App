package app.surrealar.gnss.external

import app.surrealar.settings.model.ExternalReceiverProfile
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry

/**
 * The one registry configuration for live NMEA (GnssModule's live sources and the receiver connection probe), so the
 * probe accepts exactly what the live stream accepts. Live sources (Emlid TCP, Android internal NMEA) always send
 * "*CS"; requiring it rejects a partial line that readLine() returns when the socket drops mid-sentence. Vendor
 * sentences come from every profile's extraParsers. Replay builds its own lenient registry.
 */
object LiveNmeaRegistry {
    fun create(): NmeaRegistry = DefaultNmeaRegistry.create(
        verifyChecksum = true,
        requireChecksum = true,
        extraParsers = ExternalReceiverProfile.allExtraParsers(),
    )
}
