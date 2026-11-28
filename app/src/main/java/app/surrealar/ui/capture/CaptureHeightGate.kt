package app.surrealar.ui.capture

import io.github.pennstatecs.geokit.gnss.capture.HeightAdmission
import io.github.pennstatecs.geokit.gnss.model.Fix

/**
 * Height-quality gate for one occupation (docs/geodesy/rs4-nmea-heights.md): geokit-gnss's [HeightAdmission] (the
 * admission mechanism) plus the app's diagnostics wording. Pure apart from [log].
 *
 * - An epoch whose vertical accuracy is an invalid marker (e.g. Emlid's documented 999 m when receiver-side
 *   orthometric corrections are interrupted > 10 s) is **not averaged**: the averaging is 3-D (ECEF), so its height
 *   cannot be dropped while keeping its horizontal position. Averaging resumes by itself with the first epoch whose
 *   vertical accuracy is valid again (corrections resumed).
 * - An epoch with H and a geoid separation of exactly 0 is averaged as before (undecidable from NMEA whether
 *   field 9 is already ellipsoidal) but logged once per occupation as "ellipsoidal height uncertain".
 *
 * @param log receives one line per transition (interrupted / resumed / uncertain separation).
 */
class CaptureHeightGate(private val log: (String) -> Unit = {}) {

    private val admission = HeightAdmission()

    /** Epochs excluded because their vertical accuracy was invalid. */
    val excludedEpochs: Int get() = admission.excludedEpochs

    /** True while the latest epoch had an invalid vertical accuracy. */
    val invalidNow: Boolean get() = admission.invalidNow

    companion object {
        /** Capture-dialog status while epochs are excluded for an invalid vertical accuracy. */
        const val INVALID_STATUS: String = "Receiver height invalid (vertical accuracy marker, e.g. 999 m): " +
            "epochs are not averaged until it recovers"
    }

    /** True when [fix] may be averaged. */
    fun admit(fix: Fix): Boolean {
        val d = admission.admit(fix)
        for (t in d.transitions) log(when (t) {
            is HeightAdmission.Transition.Interrupted -> "Capture height invalid: vertical accuracy ${t.vAccM} m " +
                "(receiver-side height corrections interrupted?) — epochs not averaged until it recovers"
            is HeightAdmission.Transition.Resumed ->
                "Capture height valid again after ${t.excludedSoFar} excluded epoch(s): averaging resumes"
            HeightAdmission.Transition.SeparationZero -> "Capture height uncertain: GGA geoid separation is 0; " +
                "h = H + 0 is only right if the receiver streams ellipsoidal heights in GGA"
        })
        return d.admitted
    }
}
