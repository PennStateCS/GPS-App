package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Box3
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Vector3

/**
 * Whether a placement stage converts coordinates between frames (the model does not move relative to the world; only its
 * description changes) or physically moves the model relative to the world. Mixing the two up is the usual cause of an
 * adjustment that "jumps" when the georeferencing or registration is later refined.
 */
public enum class PlacementStageKind { COORDINATE_CONVERSION, PHYSICAL_ADJUSTMENT }

/** The role of a stage, in the canonical order the pipeline expects. */
public enum class PlacementStageRole(public val kind: PlacementStageKind) {
    /** Embedded model-file transform (glTF node matrix, IFC placement), in the model's own units and axes. */
    EMBEDDED_TRANSFORM(PlacementStageKind.COORDINATE_CONVERSION),
    /** Model length unit → metres. */
    MODEL_UNITS(PlacementStageKind.COORDINATE_CONVERSION),
    /** Model axes → (east, north, up). */
    MODEL_AXES(PlacementStageKind.COORDINATE_CONVERSION),
    /** Authoritative georeferencing: rotation, horizontal scale and origin, relative to the working origin. */
    GEOREFERENCING(PlacementStageKind.COORDINATE_CONVERSION),
    /** A deliberate physical move of the model about a pivot (the user's or designer's adjustment), working frame. */
    MODEL_ADJUSTMENT(PlacementStageKind.PHYSICAL_ADJUSTMENT),
    /** A correction to the believed relation between the target frame and the working frame (registration refinement). */
    REGISTRATION_CORRECTION(PlacementStageKind.COORDINATE_CONVERSION),
    /**
     * A final working frame → working frame map (for example a correction applied by the consumer). It must not leave the
     * working frame: [ModelPlacementPipeline.toTarget] adds the working origin to its output, and
     * [ModelPlacementPipeline.withWorkingOrigin] conjugates it by the origin shift. A map into another frame (device
     * world) belongs after [ModelPlacementPipeline.toWorking], outside the pipeline.
     */
    TARGET_PLACEMENT(PlacementStageKind.COORDINATE_CONVERSION),
}

/** One stage: an affine map from the previous stage's output to this stage's output. */
public class PlacementStage(public val name: String, public val role: PlacementStageRole, public val map: Affine3) {
    public val kind: PlacementStageKind get() = role.kind
    override fun toString(): String = "PlacementStage($name, $role)"
}

/**
 * A staged model placement: model-local coordinates → embedded transform → units → axes → georeferencing → model
 * adjustment → registration correction → final placement, every stage an [Affine3].
 *
 * All stages from [PlacementStageRole.GEOREFERENCING] onward work in coordinates RELATIVE TO [workingOrigin] (a
 * target-frame point near the site), so the composed matrix and every intermediate value stay site-sized even when the
 * target is a projected grid (10⁶ m) or ECEF (6.4·10⁶ m). Absolute coordinates are formed only at the end, by one
 * addition ([toTarget]); a millimetre adjustment therefore survives at 10⁻⁹ m resolution instead of the ≈10⁻⁹·|x|
 * spacing of doubles at the absolute magnitude.
 *
 * The embedded transform is applied in the model's own units and axes, where the file defines it; this is equivalent to
 * conjugating it into metres/ENU after the units and axes stages.
 *
 * Stage order is checked: roles must appear in the [PlacementStageRole] order (a role may repeat consecutively, for
 * example several embedded node matrices).
 */
public class ModelPlacementPipeline(public val workingOrigin: TargetPosition, stages: List<PlacementStage>) {
    public val stages: List<PlacementStage> = stages.toList()

    init {
        for (i in 1 until this.stages.size) require(this.stages[i].role.ordinal >= this.stages[i - 1].role.ordinal) {
            "Stage '${this.stages[i].name}' (${this.stages[i].role}) is out of order after ${this.stages[i - 1].role}"
        }
    }

    /** Model point → target coordinates relative to [workingOrigin]. */
    public val composite: Affine3 = this.stages.fold(Affine3.IDENTITY) { acc, s -> s.map * acc }

    private val origin = Vector3(workingOrigin.x, workingOrigin.y, workingOrigin.z)

    /** Model point → working-frame point (relative to [workingOrigin]). */
    public fun toWorking(modelPoint: Vector3): Vector3 = composite.applyPoint(modelPoint)

    /** Model point → absolute target coordinates (one final addition of [workingOrigin]). */
    public fun toTarget(modelPoint: Vector3): TargetPosition = toWorking(modelPoint).let {
        TargetPosition(workingOrigin.x + it.x, workingOrigin.y + it.y, workingOrigin.z + it.z)
    }

    /** Absolute target coordinates → model point (differences from the working origin first); null when singular. */
    public fun toModel(target: TargetPosition): Vector3? =
        composite.inverse()?.applyPoint(Vector3(target.x - workingOrigin.x, target.y - workingOrigin.y, target.z - workingOrigin.z))

    /** Every stage's output for [modelPoint], in order; the last equals [toWorking]. For diagnostics and tests. */
    public fun trace(modelPoint: Vector3): List<Pair<PlacementStage, Vector3>> {
        var p = modelPoint
        return stages.map { s -> p = s.map.applyPoint(p); s to p }
    }

    /** A model surface normal in the working frame (cofactor rule), null when the composite is singular. */
    public fun normal(modelNormal: Vector3): Vector3? = composite.applyNormal(modelNormal)

    /** The exact working-frame box of a model-space box. */
    public fun bounds(modelBox: Box3): Box3 = composite.transformBox(modelBox)

    /** The composite of the stages of one [kind] only, in order (for example the coordinate conversions alone). */
    public fun compositeOf(kind: PlacementStageKind): Affine3 =
        stages.filter { it.kind == kind }.fold(Affine3.IDENTITY) { acc, s -> s.map * acc }

    /**
     * The same placement about another working origin: every model point keeps its absolute target position. Stages from
     * GEOREFERENCING onward are conjugated by the origin shift so each keeps its meaning in the new frame; earlier stages
     * (model frame) are unchanged.
     */
    public fun withWorkingOrigin(newOrigin: TargetPosition): ModelPlacementPipeline {
        val shift = Vector3(workingOrigin.x - newOrigin.x, workingOrigin.y - newOrigin.y, workingOrigin.z - newOrigin.z)
        val first = stages.indexOfFirst { it.role.ordinal >= PlacementStageRole.GEOREFERENCING.ordinal }
        if (first < 0) return ModelPlacementPipeline(newOrigin, stages)
        val toNew = Affine3.translation(shift); val fromNew = Affine3.translation(-shift)
        val rebased = stages.mapIndexed { i, s ->
            when {
                i < first -> s
                i == first -> PlacementStage(s.name, s.role, toNew * s.map) // enters the working frame
                else -> PlacementStage(s.name, s.role, toNew * s.map * fromNew)
            }
        }
        return ModelPlacementPipeline(newOrigin, rebased)
    }

    /** A copy with [stage] inserted at its canonical position (after existing stages of the same role). */
    public fun with(stage: PlacementStage): ModelPlacementPipeline {
        val i = stages.indexOfFirst { it.role.ordinal > stage.role.ordinal }.let { if (it < 0) stages.size else it }
        return ModelPlacementPipeline(workingOrigin, stages.subList(0, i) + stage + stages.subList(i, stages.size))
    }

    public companion object {
        /**
         * The canonical pipeline for an authoritative [georeferencing]: optional embedded transform, units, axes,
         * georeferencing relative to [workingOrigin] (default: the georeferencing origin), optional physical
         * [adjustment] (pivot and translation in the working frame), optional [registrationCorrection] and optional
         * [targetPlacement], both working frame → working frame.
         *
         * The result is in the georeferencing's TARGET frame (grid coordinates for a projected grid), not east/north/up,
         * and no validation is done. For a validated placement in ENU use
         * [GeoreferenceValidationResult.placementPipeline], which adds the grid → ENU map and refuses blocked plans.
         */
        public fun of(
            georeferencing: ModelGeoreferencing,
            workingOrigin: TargetPosition = georeferencing.origin,
            embedded: Affine3? = null,
            adjustment: PivotAdjustment? = null,
            registrationCorrection: RigidTransform3? = null,
            targetPlacement: Affine3? = null,
        ): ModelPlacementPipeline = build(georeferencing, "georeferencing", georeferencing.horizontalPlacement(workingOrigin), workingOrigin,
            embedded, adjustment, registrationCorrection, targetPlacement)

        /** Shared stage layout: [georeferencingMap] takes (x′ east, y′ north, z′ up) metres to the working frame. */
        internal fun build(
            georeferencing: ModelGeoreferencing,
            georeferencingName: String,
            georeferencingMap: Affine3,
            workingOrigin: TargetPosition,
            embedded: Affine3?,
            adjustment: PivotAdjustment?,
            registrationCorrection: RigidTransform3?,
            targetPlacement: Affine3?,
        ): ModelPlacementPipeline {
            val m = georeferencing.model
            val axes = georeferencing.unitsAndAxes().let { ua -> Affine3(ua.linearRowMajor().map { it / m.unit.metres }.toDoubleArray(), Vector3.ZERO) }
            val stages = buildList {
                embedded?.let { add(PlacementStage("embedded", PlacementStageRole.EMBEDDED_TRANSFORM, it)) }
                add(PlacementStage("units ${m.unit}", PlacementStageRole.MODEL_UNITS, Affine3.diagonal(m.unit.metres, m.unit.metres, m.unit.metres)))
                add(PlacementStage("axes ${m.axes}", PlacementStageRole.MODEL_AXES, axes))
                add(PlacementStage(georeferencingName, PlacementStageRole.GEOREFERENCING, georeferencingMap))
                adjustment?.let { add(PlacementStage("adjustment", PlacementStageRole.MODEL_ADJUSTMENT, it.toAffine())) }
                registrationCorrection?.let { add(PlacementStage("registration correction", PlacementStageRole.REGISTRATION_CORRECTION, Affine3.of(it))) }
                targetPlacement?.let { add(PlacementStage("target placement", PlacementStageRole.TARGET_PLACEMENT, it)) }
            }
            return ModelPlacementPipeline(workingOrigin, stages)
        }
    }
}
