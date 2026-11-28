package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.height.EllipsoidalHeightStatus
import io.github.pennstatecs.geokit.gnss.height.ReceiverHeights
import io.github.pennstatecs.geokit.gnss.model.Fix

/**
 * Height-validity admission for one occupation, composed in front of [ObservationSession] as a filter on its fix
 * stream (the session itself is unchanged). Averaging is 3-D (ECEF), so an epoch whose height is invalid cannot be
 * averaged for its horizontal position alone: it is rejected whole.
 *
 * - An epoch whose vertical accuracy is an invalid marker ([ReceiverHeights.assess] →
 *   [EllipsoidalHeightStatus.VERTICAL_ACCURACY_INVALID], e.g. Emlid's 999 m while receiver-side orthometric
 *   corrections are interrupted) is rejected; admission resumes with the first epoch whose vertical accuracy is valid.
 * - An epoch with H and a geoid separation of exactly 0 ([EllipsoidalHeightStatus.SEPARATION_ZERO_AMBIGUOUS]) is
 *   admitted (undecidable from NMEA alone) and reported once per occupation.
 *
 * Returns structured decisions; the caller logs and displays them. Single-threaded: one instance per occupation,
 * called from the occupation's filter chain.
 */
public class HeightAdmission {

    /** A change worth reporting. */
    public sealed interface Transition {
        /** Epochs started being rejected: [vAccM] is the invalid vertical accuracy (vAcc, else vertical std dev). */
        public data class Interrupted(val vAccM: Double?) : Transition
        /** Epochs are admitted again after [excludedSoFar] rejected epoch(s) in this occupation. */
        public data class Resumed(val excludedSoFar: Int) : Transition
        /** First epoch of this occupation with a geoid separation of exactly 0 (ellipsoidal height uncertain). */
        public data object SeparationZero : Transition
    }

    /** @property admitted whether the epoch may be averaged; [transitions] the changes it caused, in order. */
    public data class Decision(val admitted: Boolean, val transitions: List<Transition>)

    /** Epochs rejected because their vertical accuracy was invalid. */
    public var excludedEpochs: Int = 0
        private set

    /** True while the latest epoch had an invalid vertical accuracy. */
    public var invalidNow: Boolean = false
        private set

    private var zeroSeparationReported = false

    public fun admit(fix: Fix): Decision {
        val a = ReceiverHeights.assess(fix)
        if (a.ellipsoidalStatus == EllipsoidalHeightStatus.VERTICAL_ACCURACY_INVALID) {
            excludedEpochs++
            val t = if (!invalidNow) listOf(Transition.Interrupted(fix.vAccM ?: fix.stdDevUpM)) else emptyList()
            invalidNow = true
            return Decision(admitted = false, transitions = t)
        }
        val t = ArrayList<Transition>(2)
        if (invalidNow) t += Transition.Resumed(excludedEpochs)
        invalidNow = false
        if (a.ellipsoidalStatus == EllipsoidalHeightStatus.SEPARATION_ZERO_AMBIGUOUS && !zeroSeparationReported) {
            zeroSeparationReported = true
            t += Transition.SeparationZero
        }
        return Decision(admitted = true, transitions = t)
    }
}
