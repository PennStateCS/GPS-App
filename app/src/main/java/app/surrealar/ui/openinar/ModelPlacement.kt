package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.model.PlacementResolution

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.ResolvedPlacement
import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.Vec3


/**
 * Effective placement for the AR renderer ([PlacementResolution]). Returns identity when no model is linked.
 *
 * Source of truth (DB v18+, Phase 2 Milestone B): the adjustment — **rotation, uniform scale and move
 * translation** — comes from the durable canonical placement columns ([CanonicalPlacement]); it is the
 * sole authority (the superseded scalar columns were dropped in v19). A row with no canonical columns
 * (an intentionally-unassigned model) inherits the model's default scale/orientation and no move. The
 * origin preset, origin offsets and vertical offset are model-anchoring metadata, **not** part of the
 * canonical adjustment, so they are always taken from the retained metadata columns + model defaults.
 *
 * The result is a display [ModelPlacement] because this preview/diagnostic adapter produces one; the
 * render path itself consumes the canonical quaternion directly via [ResolvedPlacement.resolve] /
 * [AuthoritativePlacement.fromCanonical], with no Euler round-trip (§6). A torn/invalid canonical record
 * is handled by [ResolvedPlacement.resolve] (surfaced, not drawn); here, where only a display placement
 * is needed, it falls back to the model-default pose.
 *
 * [ModelPlacement] itself lives in geokit-ar; this adapter stays in the app because it reads the database entities.
 */
fun ModelPlacement.Companion.resolve(coordinate: CoordinateEntity, model: ModelEntity?): ModelPlacement {
    if (model == null) return ModelPlacement()
    // Anchoring metadata (retained columns + model defaults) and the model-default scale/orientation; the
    // dropped scalar adjustment fields are gone, so scale/yaw/pitch/roll/move resolve to their defaults here.
    val base = PlacementResolution.resolve(
        scale = null, defaultScale = model.defaultScale,
        yawDeg = null, defaultYawDeg = model.defaultYawDeg,
        pitchDeg = null, rollDeg = null,
        verticalOffsetM = coordinate.modelVerticalOffsetM,
        originOffsetXM = coordinate.modelOriginOffsetXM, originOffsetYM = coordinate.modelOriginOffsetYM,
        originOffsetZM = coordinate.modelOriginOffsetZM,
        defaultOriginOffsetXM = model.originOffsetXM, defaultOriginOffsetYM = model.originOffsetYM,
        defaultOriginOffsetZM = model.originOffsetZM,
        placementOrigin = coordinate.modelPlacementOrigin,
        moveEastM = null, moveNorthM = null, moveUpM = null,
    )
    val canonical = CanonicalPlacement.fromColumns(
        coordinate.modelQuatW, coordinate.modelQuatX, coordinate.modelQuatY, coordinate.modelQuatZ,
        coordinate.modelAdjScale, coordinate.modelAdjEusXM, coordinate.modelAdjEusYM, coordinate.modelAdjEusZM,
    ) ?: return base
    // Canonical columns are authoritative: rebuild rotation / scale / move from the quaternion, keep metadata as resolved.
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

/**
 * The render-path [ResolvedPlacement] for a coordinate (Milestone B5): the authoritative
 * [CanonicalPlacement] plus the model-anchoring metadata, with no model yielding [ResolvedPlacement.IDENTITY].
 *
 * The eight canonical columns are classified by [CanonicalPlacement.readColumns] so a torn or corrupt
 * record does not silently become a made-up placement (§9):
 *  - [CanonicalPlacement.ColumnState.Present] → the stored quaternion placement, used directly;
 *  - [CanonicalPlacement.ColumnState.Absent] → never written: inherit the model default by freezing the
 *    model-aware scalar resolution ([CanonicalPlacement.fromResolved]); after the v19 migration every
 *    model-linked row is frozen, so this is the unassigned-default path, not a legacy-scalar read;
 *  - [CanonicalPlacement.ColumnState.Incomplete] / [CanonicalPlacement.ColumnState.Invalid] → not
 *    renderable; the renderer skips the model and surfaces `statusReason`.
 *
 * The anchoring metadata (origin preset, origin offset, vertical offset) is model-authoring metadata,
 * resolved the same way regardless of the canonical state via the display [resolve] above.
 */
fun ResolvedPlacement.Companion.resolve(coordinate: CoordinateEntity, model: ModelEntity?): ResolvedPlacement {
    if (model == null) return ResolvedPlacement.IDENTITY
    val base = ModelPlacement.resolve(coordinate, model)
    val origin = base.placementOrigin
    val offset = Vec3(base.originOffsetXM, base.originOffsetYM, base.originOffsetZM)
    val vertical = base.verticalOffsetM
    return when (val state = CanonicalPlacement.readColumns(
        coordinate.modelQuatW, coordinate.modelQuatX, coordinate.modelQuatY, coordinate.modelQuatZ,
        coordinate.modelAdjScale, coordinate.modelAdjEusXM, coordinate.modelAdjEusYM, coordinate.modelAdjEusZM,
    )) {
        is CanonicalPlacement.ColumnState.Present ->
            ResolvedPlacement(state.placement, origin, offset, vertical)
        CanonicalPlacement.ColumnState.Absent ->
            ResolvedPlacement(CanonicalPlacement.fromResolved(base), origin, offset, vertical)
        is CanonicalPlacement.ColumnState.Incomplete ->
            ResolvedPlacement(null, origin, offset, vertical,
                "canonical placement incomplete (${state.presentCount}/8 columns written)")
        is CanonicalPlacement.ColumnState.Invalid ->
            ResolvedPlacement(null, origin, offset, vertical, "canonical placement invalid: ${state.reason}")
    }
}

/**
 * A transient [ResolvedPlacement] from a display/gesture [ModelPlacement], used only where a scalar
 * placement must be rendered but the row's authoritative canonical base is unavailable (e.g. a model
 * unlinked mid-registration-preview). This goes through [CanonicalPlacement.fromResolved] (Euler), so it
 * is **not** the normal render path — the normal path keeps the quaternion authoritative via
 * [ResolvedPlacement.resolve] / [ResolvedPlacement.withMove].
 */
fun ResolvedPlacement.Companion.fromDisplay(placement: ModelPlacement): ResolvedPlacement =
    ResolvedPlacement(
        CanonicalPlacement.fromResolved(placement),
        placement.placementOrigin,
        Vec3(placement.originOffsetXM, placement.originOffsetYM, placement.originOffsetZM),
        placement.verticalOffsetM,
    )
