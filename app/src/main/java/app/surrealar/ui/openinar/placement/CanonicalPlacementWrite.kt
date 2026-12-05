package app.surrealar.ui.openinar.placement

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.PlacementResolution

/**
 * Milestone B5 write path: make the eight canonical placement columns the authority every write to a
 * model-linked coordinate produces.
 *
 * The UI edit, model-assignment and readiness one-tap-fix paths set the *scalar* placement fields
 * directly — absolute values the operator chose, or the model default at assignment. Since the render
 * path now reads the canonical columns ([ResolvedPlacement.resolve]) and prefers them when present, a
 * write that touched only the scalars would be ignored (a stale canonical quaternion would win). These
 * helpers recompute the canonical columns from the coordinate's current scalar pose + the model
 * defaults, **ignoring any pre-existing canonical columns**, so the just-written pose is authoritative.
 *
 * The scalar fields are left unchanged as a transitional mirror; they and the canonical columns describe
 * the same pose after a write, until the v19 migration drops the superseded scalar columns.
 *
 * Only the *adjustment* (rotation, uniform scale, move translation) is canonical. The anchoring metadata
 * ([Coordinate.modelPlacementOrigin], `modelOriginOffset*M`, [Coordinate.modelVerticalOffsetM]) is
 * resolved at render time and is not part of the canonical columns, so edits that touch only anchoring
 * metadata do not need these helpers.
 */

/** Resolve [this] coordinate's scalar placement against [model]'s defaults — canonical columns ignored. */
private fun Coordinate.resolveScalarPose(model: Model): ModelPlacement =
    PlacementResolution.resolve(
        scale = modelScale, defaultScale = model.defaultScale,
        yawDeg = modelYawDeg, defaultYawDeg = model.defaultYawDeg,
        pitchDeg = modelPitchDeg, rollDeg = modelRollDeg,
        verticalOffsetM = modelVerticalOffsetM,
        originOffsetXM = modelOriginOffsetXM, originOffsetYM = modelOriginOffsetYM, originOffsetZM = modelOriginOffsetZM,
        defaultOriginOffsetXM = model.originOffsetXM,
        defaultOriginOffsetYM = model.originOffsetYM,
        defaultOriginOffsetZM = model.originOffsetZM,
        placementOrigin = modelPlacementOrigin,
        moveEastM = modelMoveEastM, moveNorthM = modelMoveNorthM, moveUpM = modelMoveUpM,
    )

/**
 * [this] with its eight canonical placement columns frozen from its current scalar pose + [model]
 * defaults. With no model linked ([model] null or [Coordinate.modelId] null) every placement column is
 * cleared ([withPlacementCleared]).
 *
 * §13 model-default inheritance: callers apply this at model assignment, so a placed model carries an
 * explicit canonical pose from that moment and does not shift when the shared model default is later
 * edited. Editing the default only affects assignments made afterward.
 */
fun Coordinate.withCanonicalFromScalars(model: Model?): Coordinate {
    if (model == null || modelId == null) return withPlacementCleared()
    val k = CanonicalPlacement.fromResolved(resolveScalarPose(model)).toColumns()
    return copy(
        modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
        modelAdjScale = k.scale,
        modelAdjEusXM = k.eastUpSouthXM, modelAdjEusYM = k.eastUpSouthYM, modelAdjEusZM = k.eastUpSouthZM,
    )
}

/**
 * [this] with every per-coordinate model placement column cleared — the scalar overrides *and* the
 * canonical columns — so unlinking a model and a future re-link both start from the model's defaults
 * rather than a stale pose. The model link fields (`modelId`, `icon`, `iconKey`) are the caller's to set.
 */
fun Coordinate.withPlacementCleared(): Coordinate = copy(
    modelScale = null, modelYawDeg = null, modelPitchDeg = null, modelRollDeg = null,
    modelVerticalOffsetM = null,
    modelOriginOffsetXM = null, modelOriginOffsetYM = null, modelOriginOffsetZM = null,
    modelMoveEastM = null, modelMoveNorthM = null, modelMoveUpM = null,
    modelQuatW = null, modelQuatX = null, modelQuatY = null, modelQuatZ = null,
    modelAdjScale = null, modelAdjEusXM = null, modelAdjEusYM = null, modelAdjEusZM = null,
)
