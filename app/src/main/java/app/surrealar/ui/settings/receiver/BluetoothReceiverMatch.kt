package app.surrealar.ui.settings.receiver

import java.util.Locale

/**
 * Heuristic for which PAIRED Bluetooth devices are likely GNSS receivers, so the picker can surface them first while
 * still letting the user choose ANY paired device (pure, unit-tested). The match is a case-insensitive substring of the
 * device's advertised name against known receiver families and generic GNSS/RTK terms. A null/blank name is never a
 * likely receiver (it still appears under "all paired devices").
 *
 * Field note: Emlid Reach units advertise as "Reach", "Reach6", "Reach RS2+", "Reach RS4" etc. (see the orchestration
 * findings — the Bluetooth name does not encode the exact model), so plain "reach" matches.
 */
object BluetoothReceiverMatch {

    /** Substrings that strongly suggest a survey/GNSS receiver. Keep lowercase. */
    private val KEYWORDS = listOf(
        "reach", "emlid",
        "rs2", "rs3", "rs4",
        "gnss", "gps", "rtk", "glonass", "nmea",
        "u-blox", "ublox", "septentrio", "trimble", "leica", "topcon", "spectra",
        "sparkfun", "ardusimple", "simplertk", "zed-f9", "f9p",
    )

    /** True when [name] (the paired device's name) looks like a GNSS receiver. */
    fun isLikelyReceiver(name: String?): Boolean {
        val n = name?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (n.isEmpty()) return false
        return KEYWORDS.any { n.contains(it) }
    }
}
