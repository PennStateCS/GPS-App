package app.surrealar.receiver.tilt

import app.surrealar.settings.model.CompensatedOutputSetting
import app.surrealar.settings.model.ExternalReceiverProfile
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidPositionReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltAssociation
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltState
import io.github.pennstatecs.geokit.receiver.emlid.tilt.PositionReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.TiltMatch

/**
 * What one external epoch means for the app (Phase 4 WP C), on top of geokit's
 * [EmlidPositionReference.classify].
 */
enum class EpochReference {
    /** The receiver's antenna phase centre: today's maths (pole height + phase-centre offset subtracted). */
    ANTENNA,
    /**
     * Not established, but nothing suggests a compensated position (no ETC, or the output setting is unknown
     * and the tilt engine is off / not reported): today's maths, shown as "uncertain".
     */
    ANTENNA_UNCERTAIN,
    /** The receiver already moved the position to the pole tip: the app must NOT subtract pole height / PCO. */
    POLE_TIP,
    /** May already be the pole tip: never reduced, never averaged (excluded from captures). */
    MAY_BE_COMPENSATED,
    /** Not an RS4 / RS4 Pro profile (RS2+, generic NMEA, internal GNSS) and no ETC in the stream: unchanged behaviour, no tilt logic. */
    NOT_APPLICABLE,
}

/** [reference] for one epoch, with geokit's [result] (null when not applicable) and the ETC association. */
data class EpochClassification(
    val reference: EpochReference,
    val result: EmlidPositionReference.Result?,
    val tilt: EmlidTiltAssociation?,
) {
    /** The matched ETC carries a receiver notification (compensation degraded). */
    val hasWarning: Boolean get() = result?.hasWarning == true
}

/**
 * Pure rules turning geokit's per-epoch classification into the app's [EpochReference]. No maths: positions are
 * never changed here; it only decides which interpretation an epoch has.
 *
 * Conservative rule (applied by geokit's [EmlidPositionReference.classify] since 2026-11-28): with the setting still
 * UNKNOWN, Emlid Flow could be sending compensated NMEA whenever the tilt engine is on, so such an epoch is
 * [EpochReference.MAY_BE_COMPENSATED] when the matched ETC shows the engine on (any state but OFF), or when the epoch
 * could not be matched while the last ETC (live or stale) showed it on. Without any sign of the tilt engine (no ETC, or ETC says OFF) it stays
 * [EpochReference.ANTENNA_UNCERTAIN] / [EpochReference.ANTENNA] (today's maths).
 */
object PositionReferencePolicy {

    /** Profiles with an IMU that can stream ETC / compensated NMEA ([EmlidReachModel.hasImu]: RS4 and RS4 Pro). */
    fun appliesTo(profile: ExternalReceiverProfile?): Boolean = modelFor(profile)?.hasImu == true

    /** The geokit model of a profile (null for generic NMEA). */
    fun modelFor(profile: ExternalReceiverProfile?): EmlidReachModel? = when (profile) {
        ExternalReceiverProfile.REACH_RS2_PLUS -> EmlidReachModel.RS2_PLUS
        ExternalReceiverProfile.REACH_RS4 -> EmlidReachModel.RS4
        ExternalReceiverProfile.REACH_RS4_PRO -> EmlidReachModel.RS4_PRO
        ExternalReceiverProfile.GENERIC_NMEA_TCP, null -> null
    }

    /**
     * @param lastTiltOn the most recent ETC before this epoch showed the tilt engine on, whether or not the ETC
     *   stream is still live (a stale or dropped stream does not show the engine was switched off); used only when
     *   this epoch's own ETC could not be matched.
     *
     * A profile without tilt (RS2+, generic NMEA) is [EpochReference.NOT_APPLICABLE] while no ETC has been seen
     * (unchanged behaviour). ETC in the stream means an IMU receiver is connected under the wrong profile: the epoch
     * is then interpreted like an unreadable profile ([evaluateUnknownProfile]), never passed through untouched.
     */
    fun evaluate(
        profile: ExternalReceiverProfile?,
        output: CompensatedOutputSetting,
        firmware: String?,
        tilt: EmlidTiltAssociation,
        lastTiltOn: Boolean,
    ): EpochClassification {
        if (!appliesTo(profile)) {
            return if (tilt.match == TiltMatch.NO_ETC_SEEN) EpochClassification(EpochReference.NOT_APPLICABLE, null, tilt)
            else evaluateUnknownProfile(firmware, tilt, lastTiltOn)
        }
        val r = EmlidPositionReference.classify(modelFor(profile), output.toGeokit(), firmware, tilt, lastTiltOn)
        val ref = when (r.reference) {
            PositionReference.ANTENNA -> EpochReference.ANTENNA
            PositionReference.RECEIVER_COMPENSATED_POLE_TIP -> EpochReference.POLE_TIP
            // geokit flags mayBeCompensated for declared-ENABLED epochs it cannot classify and, conservatively, for
            // an UNKNOWN setting while the tilt engine may be on.
            PositionReference.UNKNOWN ->
                if (r.mayBeCompensated) EpochReference.MAY_BE_COMPENSATED else EpochReference.ANTENNA_UNCERTAIN
        }
        return EpochClassification(ref, r, tilt)
    }

    /**
     * [evaluate] when the receiver profile could not be read (the capture's start snapshot failed), or names a
     * receiver without tilt while the stream carries ETC: treated as an IMU-capable receiver (geokit model unknown)
     * with "Compensated NMEA output" UNKNOWN — the same conservative rules as an RS4 / RS4 Pro with the setting
     * Unknown. Never [EpochReference.POLE_TIP] (that needs the output declared ENABLED); possibly compensated when
     * the ETC shows the tilt engine on; otherwise antenna (uncertain), i.e. today's maths.
     */
    fun evaluateUnknownProfile(firmware: String?, tilt: EmlidTiltAssociation, lastTiltOn: Boolean): EpochClassification {
        val r = EmlidPositionReference.classify(null, CompensatedOutputSetting.UNKNOWN.toGeokit(), firmware, tilt, lastTiltOn)
        val ref = when (r.reference) {
            PositionReference.ANTENNA -> EpochReference.ANTENNA
            // Unreachable with output UNKNOWN; mapped defensively to "may be compensated", never to a pole tip.
            PositionReference.RECEIVER_COMPENSATED_POLE_TIP -> EpochReference.MAY_BE_COMPENSATED
            PositionReference.UNKNOWN ->
                if (r.mayBeCompensated) EpochReference.MAY_BE_COMPENSATED else EpochReference.ANTENNA_UNCERTAIN
        }
        return EpochClassification(ref, r, tilt)
    }

    /**
     * True when [state] may mean the tilt engine is on (for [evaluate]'s `lastTiltOn`): any reading other than
     * OFF, including a malformed / undocumented one (conservative). Null = no ETC.
     */
    fun isTiltOn(state: EmlidTiltState?): Boolean = state != null && state != EmlidTiltState.OFF
}
