package app.surrealar.ui.models.readiness

import app.surrealar.domain.model.Model
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.Vec3
import kotlin.math.cos
import kotlin.math.sin

/**
 * Where AR will put a model relative to its surveyed point, expressed in the model's own local frame
 * (the frame the viewer draws it in). Pure; mirrors ArFilamentRenderer's placement:
 *
 *   world = T(nudge) · Ry(yaw) · Rx(pitch) · Rz(roll) · R(180°Y) · S(effScale) · T(-anchorPoint) · local
 *
 * with anchorPoint/nudge from [ModelBounds.resolveOffsets] and effScale = unit normalisation × scale
 * (the global AR "model scale" setting is taken as 1). The surveyed point is world (0,0,0) and the
 * ground there is the world plane y = 0; [toLocal] maps world points back into the model frame.
 */
class ArPlacementPreview(
    val bounds: ModelBounds,
    val placement: ModelPlacement,
) {
    private val offsets = bounds.resolveOffsets(
        placement.placementOrigin,
        Vec3(placement.originOffsetXM, placement.originOffsetYM, placement.originOffsetZM),
        placement.verticalOffsetM,
    )

    /** Model-local point that AR puts on the anchor (before the nudge). */
    val anchorPoint: Vec3 get() = offsets.anchorPoint

    val maxHalfExtent: Float = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f

    /** Same rule as the renderer: shrink only implausibly large (wrong-unit) models. */
    val effScale: Float = io.github.pennstatecs.geokit.ar.model.ModelTransform.normalizationScale(maxHalfExtent) * placement.scale

    /** The surveyed point, in model-local coordinates. */
    val surveyedPointLocal: Vec3 get() = toLocal(Vec3(0f, 0f, 0f))

    /** Maps a world point (metres, ARCore east-up-south around the surveyed point) into the model frame. */
    fun toLocal(world: Vec3): Vec3 =
        // The renderer's inverse transform, from geokit-ar, with the renderer's own nudge (placement offset + saved
        // "move model" shift, ModelTransform.nudge), so the preview shows where AR actually draws the model.
        io.github.pennstatecs.geokit.ar.model.ModelTransform.toLocal(
            world, offsets.anchorPoint, io.github.pennstatecs.geokit.ar.model.ModelTransform.nudge(offsets, placement),
            placement.yawDeg, placement.pitchDeg, placement.rollDeg, effScale,
        )

    /** Half-size (world metres) of the ground square drawn around the surveyed point. */
    fun groundHalfSizeWorldM(): Float = (maxHalfExtent * effScale * 1.25f).coerceAtLeast(0.5f)

    companion object {
        /** Matches ArFilamentRenderer.BB_NORMALIZE_THRESHOLD_M. */
        const val NORMALIZE_THRESHOLD_M = io.github.pennstatecs.geokit.ar.model.ModelTransform.NORMALIZE_HALF_EXTENT_M

        /**
         * The placement AR uses for [link], through the renderer's own [app.surrealar.ui.openinar.PlacementResolution]
         * (per-point override → model default → hard default, invalid stored values sanitised, saved moves included).
         * No link = the default CENTER preset with the model's default scale / yaw.
         */
        fun placementFor(link: LinkFacts?, model: Model?): ModelPlacement = app.surrealar.ui.openinar.PlacementResolution.resolve(
            scale = link?.scale, defaultScale = model?.defaultScale,
            yawDeg = link?.yawDeg, defaultYawDeg = model?.defaultYawDeg,
            pitchDeg = link?.pitchDeg, rollDeg = link?.rollDeg,
            verticalOffsetM = link?.verticalOffsetM,
            originOffsetXM = link?.originOffsetXM, originOffsetYM = link?.originOffsetYM, originOffsetZM = link?.originOffsetZM,
            defaultOriginOffsetXM = model?.originOffsetXM, defaultOriginOffsetYM = model?.originOffsetYM,
            defaultOriginOffsetZM = model?.originOffsetZM,
            placementOrigin = link?.placementOrigin,
            moveEastM = link?.moveEastM, moveNorthM = link?.moveNorthM, moveUpM = link?.moveUpM,
        )

        /** "Center", "Bottom Center", "Origin", "Custom offset". */
        fun presetLabel(origin: ModelPlacementOrigin): String = when (origin) {
            ModelPlacementOrigin.ORIGIN -> "Origin"
            ModelPlacementOrigin.CENTER -> "Center"
            ModelPlacementOrigin.BOTTOM_CENTER -> "Bottom Center"
            ModelPlacementOrigin.CUSTOM -> "Custom offset"
        }
    }
}
