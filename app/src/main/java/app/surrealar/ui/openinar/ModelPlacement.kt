package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin

/**
 * The one resolution of a model's placement at a point, shared by the AR renderer ([ModelPlacement.resolve] over Room
 * entities), model readiness and the placement preview: per-point override → model default → hard default, then the
 * same sanitising of invalid stored values for every consumer:
 * - scale: missing → model default → 1; ≤ 0, NaN, infinite, or not representable as a positive finite Float → 1
 *   (0 would collapse the model and a negative scale mirror it);
 * - angles, offsets and saved moves: missing or non-finite (also after Float conversion) → the model default where one
 *   exists, else 0.
 * Saved moves are translations in the anchor's East-Up-South frame (geokit-ar `ModelTransform.nudge`); they never move
 * the geospatial anchor itself. Saving validates these values, so the sanitising only guards bad stored data.
 */
object PlacementResolution {

    /** Effective scale (see class doc). */
    fun scale(perPoint: Double?, modelDefault: Double?): Double =
        (perPoint ?: modelDefault ?: 1.0).takeIf { it.isFinite() && it > 0.0 && it.toFloat().let { f -> f.isFinite() && f > 0f } } ?: 1.0

    /** A finite length / angle, else [fallback] when that is finite, else 0. */
    fun finite(value: Double?, fallback: Double? = null): Double =
        value?.takeIf { it.isFinite() && it.toFloat().isFinite() } ?: fallback?.takeIf { it.isFinite() && it.toFloat().isFinite() } ?: 0.0

    /** Stored values (null = not set) → the placement every consumer uses. */
    fun resolve(
        scale: Double?, defaultScale: Double?,
        yawDeg: Double?, defaultYawDeg: Double?,
        pitchDeg: Double?, rollDeg: Double?,
        verticalOffsetM: Double?,
        originOffsetXM: Double?, originOffsetYM: Double?, originOffsetZM: Double?,
        defaultOriginOffsetXM: Double?, defaultOriginOffsetYM: Double?, defaultOriginOffsetZM: Double?,
        placementOrigin: String?,
        moveEastM: Double?, moveNorthM: Double?, moveUpM: Double?,
    ): ModelPlacement = ModelPlacement(
        scale = scale(scale, defaultScale).toFloat(),
        yawDeg = finite(yawDeg, defaultYawDeg).toFloat(),
        pitchDeg = finite(pitchDeg).toFloat(),
        rollDeg = finite(rollDeg).toFloat(),
        verticalOffsetM = finite(verticalOffsetM).toFloat(),
        originOffsetXM = finite(originOffsetXM, defaultOriginOffsetXM).toFloat(),
        originOffsetYM = finite(originOffsetYM, defaultOriginOffsetYM).toFloat(),
        originOffsetZM = finite(originOffsetZM, defaultOriginOffsetZM).toFloat(),
        placementOrigin = ModelPlacementOrigin.from(placementOrigin),
        moveEastM = finite(moveEastM).toFloat(),
        moveNorthM = finite(moveNorthM).toFloat(),
        moveUpM = finite(moveUpM).toFloat(),
    )
}

/**
 * Effective placement for the AR renderer ([PlacementResolution]). Returns identity when no model is linked.
 *
 * [ModelPlacement] itself lives in geokit-ar; this resolution stays in the app because it reads the database entities.
 */
fun ModelPlacement.Companion.resolve(coordinate: CoordinateEntity, model: ModelEntity?): ModelPlacement {
    if (model == null) return ModelPlacement()
    return PlacementResolution.resolve(
        scale = coordinate.modelScale, defaultScale = model.defaultScale,
        yawDeg = coordinate.modelYawDeg, defaultYawDeg = model.defaultYawDeg,
        pitchDeg = coordinate.modelPitchDeg, rollDeg = coordinate.modelRollDeg,
        verticalOffsetM = coordinate.modelVerticalOffsetM,
        originOffsetXM = coordinate.modelOriginOffsetXM, originOffsetYM = coordinate.modelOriginOffsetYM,
        originOffsetZM = coordinate.modelOriginOffsetZM,
        defaultOriginOffsetXM = model.originOffsetXM, defaultOriginOffsetYM = model.originOffsetYM,
        defaultOriginOffsetZM = model.originOffsetZM,
        placementOrigin = coordinate.modelPlacementOrigin,
        moveEastM = coordinate.modelMoveEastM, moveNorthM = coordinate.modelMoveNorthM, moveUpM = coordinate.modelMoveUpM,
    )
}
