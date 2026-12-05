package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.PlacementResolution

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin


/**
 * Effective placement for the AR renderer ([PlacementResolution]). Returns identity when no model is linked.
 *
 * Source of truth (DB v18+, Phase 2 Milestone B): when the coordinate carries the durable canonical
 * placement columns ([CanonicalPlacement]), the **rotation, uniform scale and move translation are
 * reconstructed from that quaternion** — it is authoritative. A legacy row that has no canonical columns
 * yet falls back to the scalar placement fields unchanged, so nothing regresses before the first
 * canonical write. The origin preset, origin offsets and vertical offset are model-anchoring metadata,
 * **not** part of the canonical adjustment, so they are always taken from the resolved scalar metadata.
 *
 * The reconstruction goes through display Euler angles because the renderer path consumes a
 * [ModelPlacement]; this is a lossless round-trip for every placement the app can currently produce
 * (yaw + translation, optional small pitch/roll). Routing the renderer to consume [CanonicalPlacement]
 * directly (eliminating this round-trip entirely) is the next step, deferred to keep the field-tested
 * live-move path unchanged in this slice.
 *
 * [ModelPlacement] itself lives in geokit-ar; this adapter stays in the app because it reads the database entities.
 */
fun ModelPlacement.Companion.resolve(coordinate: CoordinateEntity, model: ModelEntity?): ModelPlacement {
    if (model == null) return ModelPlacement()
    val base = PlacementResolution.resolve(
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
    val canonical = CanonicalPlacement.fromColumns(
        coordinate.modelQuatW, coordinate.modelQuatX, coordinate.modelQuatY, coordinate.modelQuatZ,
        coordinate.modelAdjScale, coordinate.modelAdjEusXM, coordinate.modelAdjEusYM, coordinate.modelAdjEusZM,
    ) ?: return base
    // Canonical columns win: rebuild rotation / scale / move from the quaternion, keep metadata as resolved.
    val (yaw, pitch, roll) = canonical.displayEulerDeg()
    val enu = ArFrames.anchorToEnu(canonical.translation.x, canonical.translation.y, canonical.translation.z)
    return base.copy(
        scale = canonical.scale.toFloat(),
        yawDeg = yaw.toFloat(), pitchDeg = pitch.toFloat(), rollDeg = roll.toFloat(),
        moveEastM = enu[0].toFloat(), moveNorthM = enu[1].toFloat(), moveUpM = enu[2].toFloat(),
    )
}

/**
 * The authoritative base [CanonicalPlacement] for a coordinate's current saved placement, for composing
 * the next operator move onto it: the durable canonical columns when present (full `Double` precision),
 * otherwise derived from the already-resolved (model-aware) [resolved] placement, so a model-linked
 * coordinate that predates its first canonical write still inherits the model default scale/orientation.
 */
fun CanonicalPlacement.Companion.fromCoordinate(
    coordinate: CoordinateEntity,
    resolved: ModelPlacement,
): CanonicalPlacement =
    CanonicalPlacement.fromColumns(
        coordinate.modelQuatW, coordinate.modelQuatX, coordinate.modelQuatY, coordinate.modelQuatZ,
        coordinate.modelAdjScale, coordinate.modelAdjEusXM, coordinate.modelAdjEusYM, coordinate.modelAdjEusZM,
    ) ?: CanonicalPlacement.fromResolved(resolved)
