package io.github.pennstatecs.geokit.ar.model

/**
 * The one resolution of a model's placement at a point, shared by the AR renderer (application adapter), model readiness and the placement preview: per-point override → model default → hard default, then the
 * same sanitising of invalid stored values for every consumer:
 * - scale: missing → model default → 1; ≤ 0, NaN, infinite, or not representable as a positive finite Float → 1
 *   (0 would collapse the model and a negative scale mirror it);
 * - angles, offsets and saved moves: missing or non-finite (also after Float conversion) → the model default where one
 *   exists, else 0.
 * Saved moves are translations in the anchor's East-Up-South frame (geokit-ar `ModelTransform.nudge`); they never move
 * the geospatial anchor itself. Saving validates these values, so the sanitising only guards bad stored data.
 */
public object PlacementResolution {

    /** Effective scale (see class doc). */
    public fun scale(perPoint: Double?, modelDefault: Double?): Double =
        (perPoint ?: modelDefault ?: 1.0).takeIf { it.isFinite() && it > 0.0 && it.toFloat().let { f -> f.isFinite() && f > 0f } } ?: 1.0

    /** A finite length / angle, else [fallback] when that is finite, else 0. */
    public fun finite(value: Double?, fallback: Double? = null): Double =
        value?.takeIf { it.isFinite() && it.toFloat().isFinite() } ?: fallback?.takeIf { it.isFinite() && it.toFloat().isFinite() } ?: 0.0

    /** Stored values (null = not set) → the placement every consumer uses. */
    public fun resolve(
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
