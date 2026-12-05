package app.surrealar.ui.openinar.placement

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.PlacementResolution

/**
 * Milestone B5 write path: the eight canonical placement columns are the one authority every write to a
 * model-linked coordinate produces (the superseded scalar columns were dropped in DB v19).
 *
 * Operator placement edits come in as absolute values — a scale/yaw/pitch/roll the operator chose, or
 * the model default at assignment. These helpers turn them into the canonical adjustment (a GeoKit
 * quaternion rotation, a uniform scale and the EUS move translation) and write the eight columns the
 * renderer reads ([ResolvedPlacement.resolve]). No app-side quaternion mathematics: the rotation is
 * built through [AuthoritativePlacement.fromDisplayEulerDeg] (GeoKit [io.github.pennstatecs.geokit.geometry.Rotation3]).
 *
 * Only the *adjustment* (rotation, uniform scale, move translation) is canonical. The anchoring metadata
 * ([Coordinate.modelPlacementOrigin], `modelOriginOffset*M`, [Coordinate.modelVerticalOffsetM]) is
 * resolved at render time and is written directly on the coordinate, not through these helpers.
 */

/**
 * This coordinate's live canonical placement, or null for any non-[CanonicalPlacement.ColumnState.Present]
 * state (absent, torn or invalid). A torn/invalid record is never silently reinterpreted here (§9) — the
 * callers that write a fresh pose start from [CanonicalPlacement.IDENTITY] when this is null.
 */
fun Coordinate.currentCanonicalPlacement(): CanonicalPlacement? =
    (CanonicalPlacement.readColumns(
        modelQuatW, modelQuatX, modelQuatY, modelQuatZ,
        modelAdjScale, modelAdjEusXM, modelAdjEusYM, modelAdjEusZM,
    ) as? CanonicalPlacement.ColumnState.Present)?.placement

/**
 * The outcome of resolving the base a durable placement write composes onto (§7 write-path integrity).
 * A corrupt stored record must never be silently turned into a valid-looking durable placement:
 *  - [Usable] — a [CanonicalPlacement.ColumnState.Present] record (authoritative), or a genuinely
 *    [CanonicalPlacement.ColumnState.Absent] one resolved to the caller's explicit model-default base
 *    (the one legitimate default-initialisation path);
 *  - [Rejected] — a [CanonicalPlacement.ColumnState.Incomplete] or [CanonicalPlacement.ColumnState.Invalid]
 *    record: a data-integrity fault the caller must surface and refuse, never overwrite with a
 *    reconstructed guess. [reason] is a short, coordinate-free description for an operator message.
 */
sealed interface CanonicalWriteBase {
    data class Usable(val placement: CanonicalPlacement) : CanonicalWriteBase
    data class Rejected(val reason: String) : CanonicalWriteBase
}

/**
 * The base this coordinate's next durable placement write composes onto (§7). A present record is
 * authoritative; a never-written (absent) record takes [absentDefault] — the model default, the only
 * legitimate default-initialisation path; a torn or invalid record is [CanonicalWriteBase.Rejected], so
 * a corrupt placement is surfaced rather than silently reconstructed into a plausible-but-wrong durable
 * placement (the same contract [app.surrealar.domain.usecase.ValidateCoordinateForSaveUseCase] enforces
 * at the save gate, applied here to the compose-base so the write cannot manufacture a valid record from
 * a corrupt one).
 */
fun Coordinate.canonicalWriteBase(absentDefault: () -> CanonicalPlacement): CanonicalWriteBase =
    when (val state = CanonicalPlacement.readColumns(
        modelQuatW, modelQuatX, modelQuatY, modelQuatZ,
        modelAdjScale, modelAdjEusXM, modelAdjEusYM, modelAdjEusZM,
    )) {
        is CanonicalPlacement.ColumnState.Present -> CanonicalWriteBase.Usable(state.placement)
        CanonicalPlacement.ColumnState.Absent -> CanonicalWriteBase.Usable(absentDefault())
        is CanonicalPlacement.ColumnState.Incomplete ->
            CanonicalWriteBase.Rejected("incomplete (${state.presentCount}/8 canonical columns written)")
        is CanonicalPlacement.ColumnState.Invalid ->
            CanonicalWriteBase.Rejected("invalid: ${state.reason}")
    }

/**
 * The resolved display placement for a model-linked coordinate as a GeoKit [ModelPlacement]: the
 * adjustment (scale, yaw/pitch/roll, move) read from the authoritative canonical columns, the anchoring
 * metadata (origin preset, origin offsets, vertical offset) from the retained columns + [model] defaults.
 * The one domain-typed resolution, shared by the coordinate-detail summary and model-readiness. A
 * coordinate with no canonical placement yields the model-default pose; a torn/invalid canonical record
 * also falls back to the model default here — the renderer surfaces it instead ([ResolvedPlacement], §9).
 */
fun Coordinate.resolveDisplayPlacement(model: Model): ModelPlacement {
    val base = PlacementResolution.resolve(
        scale = null, defaultScale = model.defaultScale,
        yawDeg = null, defaultYawDeg = model.defaultYawDeg,
        pitchDeg = null, rollDeg = null,
        verticalOffsetM = modelVerticalOffsetM,
        originOffsetXM = modelOriginOffsetXM, originOffsetYM = modelOriginOffsetYM, originOffsetZM = modelOriginOffsetZM,
        defaultOriginOffsetXM = model.originOffsetXM,
        defaultOriginOffsetYM = model.originOffsetYM,
        defaultOriginOffsetZM = model.originOffsetZM,
        placementOrigin = modelPlacementOrigin,
        moveEastM = null, moveNorthM = null, moveUpM = null,
    )
    val canonical = currentCanonicalPlacement() ?: return base
    val (yaw, pitch, roll) = canonical.displayEulerDeg()
    val enu = ArFrames.anchorToEnu(canonical.translation.x, canonical.translation.y, canonical.translation.z)
    return base.copy(
        scale = canonical.scale.toFloat(),
        yawDeg = yaw.toFloat(), pitchDeg = pitch.toFloat(), rollDeg = roll.toFloat(),
        moveEastM = enu[0].toFloat(), moveNorthM = enu[1].toFloat(), moveUpM = enu[2].toFloat(),
    )
}

/**
 * [model]'s default adjustment pose as a canonical placement: scale = `defaultScale`, rotation = yaw
 * `defaultYawDeg` (no pitch/roll), zero translation. The anchoring metadata is resolved separately at
 * render time, so it is not part of this.
 */
internal fun modelDefaultCanonical(model: Model): CanonicalPlacement =
    CanonicalPlacement.fromResolved(
        PlacementResolution.resolve(
            scale = null, defaultScale = model.defaultScale,
            yawDeg = null, defaultYawDeg = model.defaultYawDeg,
            pitchDeg = null, rollDeg = null,
            verticalOffsetM = null,
            originOffsetXM = null, originOffsetYM = null, originOffsetZM = null,
            defaultOriginOffsetXM = null, defaultOriginOffsetYM = null, defaultOriginOffsetZM = null,
            placementOrigin = null,
            moveEastM = null, moveNorthM = null, moveUpM = null,
        ),
    )

/** This coordinate with [placement] written into its eight canonical columns (the one place they are set). */
fun Coordinate.withCanonicalPlacement(placement: CanonicalPlacement): Coordinate {
    val k = placement.toColumns()
    return copy(
        modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
        modelAdjScale = k.scale,
        modelAdjEusXM = k.eastUpSouthXM, modelAdjEusYM = k.eastUpSouthYM, modelAdjEusZM = k.eastUpSouthZM,
    )
}

/**
 * §13 model assignment: freeze [model]'s current default pose into this coordinate's canonical columns,
 * so the placed model keeps that pose even if the shared model default is later edited (only future
 * assignments pick up a new default). With no model linked ([model] null or [Coordinate.modelId] null)
 * every placement column is cleared ([withPlacementCleared]).
 */
fun Coordinate.withCanonicalFromModelDefault(model: Model?): Coordinate {
    if (model == null || modelId == null) return withPlacementCleared()
    return withCanonicalPlacement(modelDefaultCanonical(model))
}

/**
 * An absolute operator edit of the adjustment: rotation from ([yawOverride], [pitchOverride],
 * [rollOverride]) degrees and uniform [scaleOverride], each null inheriting [model]'s default. The
 * existing EUS move translation is **preserved** — a manual placement edit changes orientation and scale,
 * never where the operator moved the model in AR. With no model linked every placement column is cleared.
 *
 * Returns `null` when the stored canonical record is torn or invalid (§7): the edit would otherwise
 * preserve a translation that cannot be read and would silently overwrite the corrupt record with a
 * valid-looking pose, discarding the fault. The caller surfaces the rejection and leaves the record for
 * repair (reset/reassign) instead of saving. A never-written (absent) record is fine — it starts from
 * [CanonicalPlacement.IDENTITY] (no translation yet) and the operator's absolute pose is written.
 */
fun Coordinate.withCanonicalAdjustment(
    model: Model?,
    scaleOverride: Double?,
    yawOverride: Double?,
    pitchOverride: Double?,
    rollOverride: Double?,
): Coordinate? {
    if (model == null || modelId == null) return withPlacementCleared()
    val scale = PlacementResolution.scale(scaleOverride, model.defaultScale)
    val rotation = AuthoritativePlacement.fromDisplayEulerDeg(
        PlacementResolution.finite(yawOverride, model.defaultYawDeg),
        PlacementResolution.finite(pitchOverride),
        PlacementResolution.finite(rollOverride),
    )
    val base = when (val b = canonicalWriteBase { CanonicalPlacement.IDENTITY }) {
        is CanonicalWriteBase.Usable -> b.placement
        is CanonicalWriteBase.Rejected -> return null
    }
    return withCanonicalPlacement(base.with(rotation = rotation, scale = scale))
}

/**
 * This coordinate with every per-coordinate model placement column cleared — the eight canonical columns
 * and the retained anchoring metadata (vertical offset, origin offsets) — so unlinking a model and a
 * future re-link both start from the model's defaults rather than a stale pose. The model link fields
 * (`modelId`, `icon`, `iconKey`) and the placement-origin preset are the caller's to set.
 */
fun Coordinate.withPlacementCleared(): Coordinate = copy(
    modelVerticalOffsetM = null,
    modelOriginOffsetXM = null, modelOriginOffsetYM = null, modelOriginOffsetZM = null,
    modelQuatW = null, modelQuatX = null, modelQuatY = null, modelQuatZ = null,
    modelAdjScale = null, modelAdjEusXM = null, modelAdjEusYM = null, modelAdjEusZM = null,
)

/**
 * True when [other] carries the identical per-coordinate model placement — the eight canonical columns
 * and the anchoring metadata (vertical offset, origin offsets, origin preset). Used by the edit dialog to
 * decide whether a placement actually changed before writing.
 */
fun Coordinate.samePlacementAs(other: Coordinate): Boolean =
    modelQuatW == other.modelQuatW && modelQuatX == other.modelQuatX &&
        modelQuatY == other.modelQuatY && modelQuatZ == other.modelQuatZ &&
        modelAdjScale == other.modelAdjScale &&
        modelAdjEusXM == other.modelAdjEusXM && modelAdjEusYM == other.modelAdjEusYM &&
        modelAdjEusZM == other.modelAdjEusZM &&
        modelVerticalOffsetM == other.modelVerticalOffsetM &&
        modelOriginOffsetXM == other.modelOriginOffsetXM &&
        modelOriginOffsetYM == other.modelOriginOffsetYM &&
        modelOriginOffsetZM == other.modelOriginOffsetZM &&
        modelPlacementOrigin == other.modelPlacementOrigin
