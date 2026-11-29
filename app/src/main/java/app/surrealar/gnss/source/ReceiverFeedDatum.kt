package app.surrealar.gnss.source

import app.surrealar.coords.toFixDatum
import app.surrealar.coords.toReceiverDatum
import app.surrealar.settings.model.ReceiverDatum
import io.github.pennstatecs.geokit.gnss.datum.FixDatumNormalizer
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import kotlinx.coroutines.flow.StateFlow

/**
 * The External receiver datum the GNSS feed normalises with — a thin settings adapter over geokit-gnss's
 * [FixDatumNormalizer.normalize].
 *
 * [normalise] is the [app.surrealar.gnss.bus.FixSwitchboard] fix transform (wired in GnssModule). It reads [datum] once
 * per fix and normalises with geokit exactly as before (NAD83(2011) receiver output → WGS84; ITRF2014 unchanged; internal
 * fixes untouched). The datum used travels **with the fix** ([io.github.pennstatecs.geokit.gnss.model.FixProvenance]),
 * through the switchboard's buffer and any copies, so a capture can accept only fixes normalised under the datum its
 * occupation is bound to (no settle delay, no identity side table).
 *
 * A fix without recorded provenance (never from this feed) reads as unknown (null) and is never averaged into an external
 * capture. A fix whose [normalise] throws (including an attempt to normalise twice) is never published: the switchboard
 * drops it and withdraws the live position (fail closed).
 */
class ReceiverFeedDatum(
    /** Settings → Coordinates → External receiver datum, as the feed reads it for each fix. */
    val datum: StateFlow<ReceiverDatum>,
) {
    /**
     * Normalises a non-internal [fix] to WGS84 under the current [datum], recording that datum on the returned fix.
     * Internal (device) fixes are returned unchanged: they are always WGS84.
     */
    fun normalise(fix: Fix): Fix {
        if (fix.provider == Provider.INTERNAL) return fix
        val used = datum.value   // read once: the recorded datum is exactly the one applied
        return FixDatumNormalizer.normalize(fix, used.toFixDatum())
    }

    /** The receiver datum that normalised [fix] (its recorded provenance); null when unknown. */
    fun datumOf(fix: Fix): ReceiverDatum? = fix.provenance?.takeIf { it.normalized }?.sourceDatum?.toReceiverDatum()
}
