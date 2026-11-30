package app.surrealar.receiver.tilt

import io.github.pennstatecs.geokit.gnss.capture.EpochReference

import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.capture.ReferenceEvidence
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference

/**
 * Position-reference rules for one RS4 / RS4 Pro occupation (Phase 4 WP C): geokit-gnss's receiver-neutral
 * [OccupationReferenceGate] fed with the Emlid evidence of each epoch ([evidenceOf]). Pure and single-threaded (the
 * capture's fix collector calls it in order); it never changes a position, it only admits, excludes or stops. The
 * rules are documented on [OccupationReferenceGate].
 *
 * @param noValidEpochsMs how long possibly-compensated epochs may arrive, with nothing admitted, before stopping.
 */
class CaptureReferenceGate(
    noValidEpochsMs: Long = DEFAULT_NO_VALID_EPOCHS_MS,
    referenceLossMs: Long = DEFAULT_REFERENCE_LOSS_MS,
) {

    private val gate = OccupationReferenceGate(noValidEpochsMs, referenceLossMs)

    /** The group the occupation is bound to: [io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference.ANTENNA] or [io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference.POLE_TIP]; null = none yet. */
    val bound: EpochReference? get() = gate.bound

    /** True when an averaged epoch was [io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference.ANTENNA_UNCERTAIN] (the saved point is "uncertain"). */
    val uncertainAveraged: Boolean get() = gate.uncertainAveraged

    /** Token of the epoch [decide] accepted last (until the next decide); commit it if the session averages that epoch. */
    val lastAdmission: OccupationReferenceGate.Admission? get() = gate.lastAdmission

    /** Commits [admission] (from CaptureViewModel.admitForAveraging, immediately before ObservationSession averages the epoch); false if stale. */
    fun commit(admission: OccupationReferenceGate.Admission): Boolean = gate.commit(admission)

    /** Epochs excluded so far (diagnostics). */
    val excluded: Int get() = gate.excluded

    /**
     * @param averaged epochs the occupation has already averaged (the session's accepted count).
     * @param nowMs monotonic time, for the no-valid-epochs timeout.
     */
    fun decide(c: EpochClassification, averaged: Int, nowMs: Long): OccupationReferenceGate.Decision =
        gate.decide(evidenceOf(c), averaged, nowMs)

    companion object {
        /** 10 s of possibly-compensated epochs (50 at 5 Hz) with nothing admissible. */
        const val DEFAULT_NO_VALID_EPOCHS_MS = 10_000L
        /**
         * 10 s of suspended averaging (unmatched / stale tilt evidence or a receiver warning) during an occupation
         * before it stops; one dropped ETC (5 Hz) is far inside this grace period.
         */
        const val DEFAULT_REFERENCE_LOSS_MS = 10_000L

        /** The Emlid classification of one epoch in receiver-neutral terms. */
        fun evidenceOf(c: EpochClassification): ReferenceEvidence = EmlidEpochReference.evidence(c.reference, c.result, c.tilt)
    }
}
