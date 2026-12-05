package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.datum.FrameKind
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import kotlin.math.abs

/** How the reference frame of a model's georeferencing relates to the frame the caller works in. */
public enum class FrameRelation {
    /** Both labels resolve to the same [ReferenceFrame]. */
    SAME_FRAME,

    /** The labels resolve to different frames whose coordinate numbers are identical by definition (WGS84 (ITRF2014) and ITRF2014). */
    ALIAS,

    /** Both labels resolve to frames whose coordinates differ. No transformation is applied. */
    DIFFERENT_FRAME,

    /** Neither label is a frame GeoKit knows, but the labels are the same after normalisation. The frame kind is unknown. */
    UNRECOGNISED_SAME_LABEL,

    /** At least one label is unknown and the labels differ: the frames cannot be shown to be the same. */
    UNRECOGNISED_DIFFERENT_LABEL,
}

/** How the two coordinate epochs relate. */
public enum class EpochRelation {
    /** Both epochs are given and so close (within [FrameCompatibility.EPOCH_MATCH_YEARS]) that their motion is within tolerance. */
    MATCH,

    /** Both epochs are given and differ, but the largest possible motion over the difference is within tolerance. */
    DIFFERS_WITHIN_TOLERANCE,

    /** Both epochs are given and the largest possible motion over the difference exceeds tolerance. */
    DIFFERS_BEYOND_TOLERANCE,

    /** One or both epochs are missing, so the motion between them cannot be bounded. */
    MISSING,

    /** The frames are different or cannot be shown to be the same, so comparing epochs has no meaning. */
    NOT_APPLICABLE,
}

/**
 * The result of comparing a model's [FrameEpoch] with the caller's working [FrameEpoch].
 *
 * Nothing is transformed. GeoKit applies no velocity model here, so an epoch difference is measured against
 * [FrameCompatibility.ASSUMED_SITE_SPEED_M_PER_YEAR], an assumed steady-motion allowance, not a guaranteed bound.
 *
 * @property modelFrame the model's frame, null when its label is not a frame GeoKit knows.
 * @property workingFrame the working frame, null when its label is not a frame GeoKit knows.
 * @property kind global (dynamic) or plate-fixed (near-static) for a resolved frame, null when unknown.
 * @property epochDifferenceYears |model epoch − working epoch|, null when either is missing.
 * @property motionBoundM epochDifferenceYears × [FrameCompatibility.ASSUMED_SITE_SPEED_M_PER_YEAR] (steady motion only;
 *   see that constant), null when not computable.
 * @property ensemble true when the frame is a datum ensemble (WGS 84 with no realisation), accurate to 2 m only.
 */
public class FrameCompatibility internal constructor(
    public val modelFrame: ReferenceFrame?,
    public val workingFrame: ReferenceFrame?,
    public val frameRelation: FrameRelation,
    public val kind: FrameKind?,
    public val epochRelation: EpochRelation,
    public val epochDifferenceYears: Double?,
    public val motionBoundM: Double?,
    public val ensemble: Boolean,
) {
    /** True when the frames are the same (or aliases) and the epochs match or differ within tolerance. */
    public val isCompatible: Boolean
        get() = (frameRelation == FrameRelation.SAME_FRAME || frameRelation == FrameRelation.ALIAS) && !ensemble &&
            (epochRelation == EpochRelation.MATCH || epochRelation == EpochRelation.DIFFERS_WITHIN_TOLERANCE)

    override fun toString(): String =
        "FrameCompatibility($frameRelation, kind=$kind, epoch=$epochRelation, Δt=$epochDifferenceYears, bound=$motionBoundM m, ensemble=$ensemble)"

    public companion object {
        /**
         * Assumed allowance for steady horizontal site motion, used to turn an epoch difference into a distance:
         * 0.1 m/yr. It covers ordinary tectonic and fault-zone rates — the fastest plate motions in ITRF are about
         * 7–9 cm/yr (Pacific, Australian plates) and plate-fixed fault-zone sites move a few cm/yr — so a difference of
         * Δt years is taken to move a site by about 0.1·Δt m.
         *
         * It is an assumption, not a physical guarantee, and episodic displacement can exceed it by orders of magnitude:
         * coseismic offsets (decimetres to metres in seconds), rapid groundwater or mining subsidence (tenths of a metre
         * per year), post-seismic transients, uplift and landslides. A frame and epoch that this allowance reports as
         * compatible are therefore only consistent *under steady motion*; a site with a known velocity or a recent
         * episodic event needs its own check. GeoKit applies no velocity model and does not know the site's history.
         */
        public const val ASSUMED_SITE_SPEED_M_PER_YEAR: Double = 0.1

        /** Epochs closer than this (about 9 hours) are treated as equal, provided their motion bound is within tolerance. */
        public const val EPOCH_MATCH_YEARS: Double = 1e-3

        /** Accuracy of a datum ensemble (EPSG states 2 m for the WGS 84 ensemble). */
        public const val ENSEMBLE_ACCURACY_M: Double = 2.0

        /**
         * The [ReferenceFrame] a free-text label names, matching the stable id or the display name after dropping case,
         * spaces and punctuation ("NAD83(2011)", "nad83-2011" and "NAD 83 (2011)" all give [ReferenceFrame.NAD83_2011]).
         * Null for a label that is not a frame GeoKit knows. Never guesses between frames.
         */
        public fun resolve(label: String): ReferenceFrame? = byKey[key(label)]

        internal fun key(label: String): String = label.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

        private val byKey: Map<String, ReferenceFrame> = buildMap {
            for (f in ReferenceFrame.entries) for (k in listOf(key(f.id), key(f.displayName))) {
                val prior = put(k, f)
                check(prior == null || prior == f) { "Frame label key '$k' is ambiguous: $prior and $f" }
            }
        }

        /**
         * Compares [model] (the georeferencing's frame) with [working] (the caller's frame). [toleranceM] is the
         * placement tolerance an epoch difference is measured against.
         */
        public fun assess(model: FrameEpoch, working: FrameEpoch, toleranceM: Double): FrameCompatibility {
            require(toleranceM.isFinite() && toleranceM > 0) { "Tolerance must be positive" }
            val mf = resolve(model.frameId)
            val wf = resolve(working.frameId)
            val relation = when {
                mf != null && wf != null -> when {
                    mf == wf -> FrameRelation.SAME_FRAME
                    mf.coordinatesFrame == wf.coordinatesFrame -> FrameRelation.ALIAS
                    else -> FrameRelation.DIFFERENT_FRAME
                }
                mf == null && wf == null && key(model.frameId) == key(working.frameId) -> FrameRelation.UNRECOGNISED_SAME_LABEL
                else -> FrameRelation.UNRECOGNISED_DIFFERENT_LABEL
            }
            val comparable = relation == FrameRelation.SAME_FRAME || relation == FrameRelation.ALIAS ||
                relation == FrameRelation.UNRECOGNISED_SAME_LABEL
            val me = model.epochYear
            val we = working.epochYear
            val dt = if (me != null && we != null) abs(me - we) else null
            val bound = dt?.let { it * ASSUMED_SITE_SPEED_M_PER_YEAR }
            val epoch = when {
                !comparable -> EpochRelation.NOT_APPLICABLE
                dt == null -> EpochRelation.MISSING
                // MATCH only when the epochs are effectively identical AND their motion is within tolerance, so MATCH
                // always implies within-tolerance — even when the requested tolerance is finer than the motion over the
                // match window (EPOCH_MATCH_YEARS × ASSUMED_SITE_SPEED_M_PER_YEAR ≈ 0.1 mm).
                dt <= EPOCH_MATCH_YEARS && bound!! <= toleranceM -> EpochRelation.MATCH
                bound!! <= toleranceM -> EpochRelation.DIFFERS_WITHIN_TOLERANCE
                else -> EpochRelation.DIFFERS_BEYOND_TOLERANCE
            }
            val kind = if (comparable) (mf ?: wf)?.kind else null
            val ensemble = mf == ReferenceFrame.WGS84 || wf == ReferenceFrame.WGS84
            return FrameCompatibility(mf, wf, relation, kind, epoch, dt, bound, ensemble)
        }
    }
}
