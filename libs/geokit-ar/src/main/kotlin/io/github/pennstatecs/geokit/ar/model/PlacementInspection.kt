package io.github.pennstatecs.geokit.ar.model

import kotlin.math.abs
import kotlin.math.roundToInt

/** Geometry-only inspection of a placed model; tolerances and display policy belong to callers. */
public object PlacementInspection {
    /** Where the placed model's base sits relative to the reference surface. */
    public enum class Contact { ON_REFERENCE, BELOW_REFERENCE, ABOVE_REFERENCE }

    /** Inspection result: the model's bottom and top heights, the tolerance used, the [Contact] state,
     *  the percent of model height below the reference, and a suggested vertical offset to seat it. */
    public data class Result(val bottomM: Double, val topM: Double, val toleranceM: Double,
        val contact: Contact, val belowReferenceHeightPercent: Int, val suggestedVerticalOffsetM: Double)

    /** Vertical extent including the outer placement nudge and saved upward move.
     * Uses the existing double-precision readiness convention.
     */
    public fun extent(bounds: ModelBounds, origin: ModelPlacementOrigin, customOffset: Vec3,
        verticalOffsetM: Double, moveUpM: Double, effectiveScale: Double,
        pitchDeg: Double, rollDeg: Double): ModelTransform.VerticalExtent {
        val offsets = bounds.resolveOffsets(origin,customOffset,verticalOffsetM.toFloat())
        val extent = ModelTransform.verticalExtent(bounds,offsets.anchorPoint,effectiveScale,pitchDeg,rollDeg)
        val nudge = offsets.nudge.y.toDouble() + moveUpM
        return ModelTransform.VerticalExtent(extent.bottomM+nudge,extent.topM+nudge)
    }

    /** Percent refers to bounding-box height, not volume or mesh intersection. */
    public fun inspect(bottomM: Double, topM: Double, verticalOffsetM: Double,
        minimumToleranceM: Double, toleranceFraction: Double): Result {
        require(minimumToleranceM.isFinite() && minimumToleranceM >= 0 &&
            toleranceFraction.isFinite() && toleranceFraction >= 0)
        require(bottomM.isFinite() && topM.isFinite() && topM >= bottomM && verticalOffsetM.isFinite()) {
            "Invalid placement extent"
        }
        val height = topM-bottomM
        val tolerance = maxOf(minimumToleranceM,toleranceFraction*height)
        require(height.isFinite() && tolerance.isFinite() && (verticalOffsetM-bottomM).isFinite()) {
            "Placement extent overflow"
        }
        val contact = when {
            abs(bottomM)<=tolerance -> Contact.ON_REFERENCE
            bottomM<0 -> Contact.BELOW_REFERENCE
            else -> Contact.ABOVE_REFERENCE
        }
        val percent = if (contact != Contact.BELOW_REFERENCE) 0
            else if (height>0) (minOf(-bottomM,height)/height*100).roundToInt() else 100
        return Result(bottomM,topM,tolerance,contact,percent,verticalOffsetM-bottomM)
    }

    /** Whether the vertical dimension is small relative to both horizontal dimensions. */
    public fun isFlat(widthM: Double, depthM: Double, heightM: Double,
        minimumLargestSideM: Double, ratio: Double): Boolean =
        !(maxOf(widthM,depthM,heightM)<minimumLargestSideM || heightM>=ratio*minOf(widthM,depthM))
}
