package app.surrealar.gnss.format

import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import java.util.Locale

/**
 * Single source of truth for GNSS status wording shown across the app (toolbar, capture dialog,
 * Settings receiver card, diagnostic report, coordinate badges). Centralizing the labels here
 * prevents the same RTK/source strings from drifting between screens.
 *
 * Pure: no Android types, so it is trivially unit-testable. Callers map levels → colors themselves.
 */
object GnssStatusFormatter {

    /**
     * Source label shown next to the live data ("Internal" for internal GPS, otherwise the selected
     * external receiver profile's short label). [externalLabel] defaults to "RS2+" so existing
     * callers and tests keep their previous wording until a profile label is supplied.
     */
    /** Source label for an external receiver whose profile isn't known yet (never a vendor name). */
    const val EXTERNAL_FALLBACK_LABEL = "External"

    fun formatSource(isInternal: Boolean, externalLabel: String = EXTERNAL_FALLBACK_LABEL): String =
        if (isInternal) "Internal" else externalLabel

    /**
     * Fix/SOL label, in Emlid Flow's terms (what students also use): external receivers show the full
     * RTK ladder ("Fix"/"Float"/"DGPS"/"Single"/"DR"/"No Fix"); internal GNSS has no corrections, so
     * it collapses to "Single"/"No Fix".
     */
    fun formatFixStatus(status: RtkStatus, isInternal: Boolean): String =
        if (isInternal) {
            when (status) {
                RtkStatus.NONE, RtkStatus.INVALID -> "No Fix"
                else -> "Single"
            }
        } else {
            when (status) {
                RtkStatus.NONE           -> "No Fix"
                RtkStatus.SINGLE         -> "Single"
                RtkStatus.DGPS           -> "DGPS"
                RtkStatus.FLOAT          -> "Float"
                RtkStatus.FIX            -> "Fix"
                RtkStatus.DEAD_RECKONING -> "DR"
                RtkStatus.INVALID        -> "No Fix"
            }
        }

    /**
     * Capture-dialog fix label from a raw status name (e.g. a stored `rtkStatus` string). Differs
     * from [formatFixStatus] in its fallback: any unrecognized value (including DEAD_RECKONING,
     * INVALID, or null) maps to "Unknown" rather than "No Fix"/"DR". Matches the capture dialog's
     * existing `shortFix` wording exactly.
     */
    fun formatCaptureFixStatus(rawStatusName: String?): String =
        when (rawStatusName?.uppercase(Locale.US)) {
            "FIX"    -> "Fix"
            "FLOAT"  -> "Float"
            "DGPS"   -> "DGPS"
            "SINGLE" -> "Single"
            "NONE"   -> "No Fix"
            else     -> "Unknown"
        }

    /** Horizontal accuracy in meters, e.g. "±0.02 m". Caller decides the null/placeholder case. */
    fun formatAccuracyMeters(hAccM: Double): String =
        "±${String.format(Locale.US, "%.2f", hAccM)} m"

    /** Horizontal and vertical accuracy with one unit, e.g. "±0.02 V ±0.04 m" (follows an "H" label). */
    fun formatHorizontalVerticalAccuracy(hAccM: Double, vAccM: Double): String =
        "±${String.format(Locale.US, "%.2f", hAccM)} V ±${String.format(Locale.US, "%.2f", vAccM)} m"

    /** Satellites used/visible, e.g. "12/20". */
    fun formatSatellites(used: Int, visible: Int): String = "$used/$visible"

    /** Prefer available sky counts, otherwise reported fix counts. Never invent a denominator. */
    data class SatelliteCounts(val used:Int?,val visible:Int?) {
        fun compact():String?=when {
            used!=null && visible!=null -> "$used/$visible"
            used!=null -> "$used used"
            visible!=null -> "$visible visible"
            else -> null
        }
        fun description():String?=when {
            used!=null && visible!=null -> "Satellites $used used of $visible"
            used!=null -> "Satellites $used used, visible count unknown"
            visible!=null -> "Satellites $visible visible, used count unknown"
            else -> null
        }
    }

    fun satelliteCounts(skyUsed:Int,skyVisible:Int,fixUsed:Int?,fixVisible:Int?):SatelliteCounts {
        val used=skyUsed.takeIf { it>0 } ?: fixUsed?.takeIf { it>=0 }
        val visible=skyVisible.takeIf { it>0 } ?: fixVisible?.takeIf { it>=0 }
        // Inconsistent counts can come from different epochs. Do not invent a new visible count.
        return SatelliteCounts(used,visible?.takeUnless { used!=null && it<used })
    }

    /** Differential/RTK correction age, e.g. "Age 3s"; null when not reported or negative. */
    fun formatCorrectionAge(diffAgeS: Double?): String? =
        diffAgeS?.let { if (it >= 0) "Age ${formatAgeSeconds(it)}" else null }

    /**
     * Correction age for display: one decimal under 10 s ("1.8s"), whole seconds above ("13s").
     * Rounded, never truncated — 1.8 s used to read "1s".
     */
    fun formatAgeSeconds(ageS: Double): String {
        val oneDecimal = Math.round(ageS * 10.0) / 10.0
        return if (oneDecimal < 10.0) String.format(java.util.Locale.US, "%.1fs", oneDecimal)
        else "${Math.round(ageS)}s"
    }
}
