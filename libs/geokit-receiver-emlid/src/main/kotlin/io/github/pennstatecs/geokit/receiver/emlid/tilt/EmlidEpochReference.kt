package io.github.pennstatecs.geokit.receiver.emlid.tilt

import io.github.pennstatecs.geokit.gnss.capture.EpochReference
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.capture.ReferenceEvidence

/**
 * Maps Emlid's per-epoch classification onto geokit-gnss's receiver-neutral [EpochReference] and the evidence
 * [OccupationReferenceGate] needs, so any consumer can keep an occupation to one reference without app types.
 */
public object EmlidEpochReference {

    /**
     * The neutral reference of a [EmlidPositionReference.classify] result: ANTENNA / POLE_TIP as classified; an
     * UNKNOWN reference is [EpochReference.MAY_BE_COMPENSATED] when the result says the GGA may already be the pole
     * tip, otherwise [EpochReference.ANTENNA_UNCERTAIN] (antenna maths, flagged as uncertain).
     */
    public fun of(result: EmlidPositionReference.Result): EpochReference = when (result.reference) {
        PositionReference.ANTENNA -> EpochReference.ANTENNA
        PositionReference.RECEIVER_COMPENSATED_POLE_TIP -> EpochReference.POLE_TIP
        PositionReference.UNKNOWN ->
            if (result.mayBeCompensated) EpochReference.MAY_BE_COMPENSATED else EpochReference.ANTENNA_UNCERTAIN
    }

    /** The [ReferenceEvidence] of one epoch for [OccupationReferenceGate.decide]. */
    public fun evidence(
        reference: EpochReference,
        result: EmlidPositionReference.Result?,
        tilt: EmlidTiltAssociation?,
    ): ReferenceEvidence {
        val match = tilt?.match
        return ReferenceEvidence(
            reference = reference,
            tiltMatched = match == TiltMatch.MATCHED,
            tiltStreamStale = match == TiltMatch.ETC_STREAM_STALE,
            firmwareUnconfirmed = result?.reason == EmlidPositionReference.Reason.FIRMWARE_UNKNOWN_OR_TOO_OLD,
            receiverWarning = result?.hasWarning == true,
            reason = result?.reason?.name,
            matchDetail = match?.name,
        )
    }
}
