package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Axis
import io.github.pennstatecs.geokit.geometry.EulerSequence
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.georef.ModelPlacementPipeline
import io.github.pennstatecs.geokit.georef.PlacementStage
import io.github.pennstatecs.geokit.georef.PlacementStageKind
import io.github.pennstatecs.geokit.georef.PlacementStageRole
import io.github.pennstatecs.geokit.georef.TargetPosition

/**
 * The authoritative in-app representation of where a model sits (Phase 2, Milestone A).
 *
 * This is the single source of truth for model placement. It is built **entirely** on the GeoKit
 * transformation library ([PivotAdjustment], [Affine3], [Rotation3], [ModelPlacementPipeline]); it
 * implements no quaternion, matrix or transformation mathematics of its own. It supersedes the
 * scattered scalar representation (Euler `yawDeg`/`pitchDeg`/`rollDeg` degrees + a separate `scale`
 * + ENU `move*` on [ModelPlacement]), which cannot compose, invert exactly across all three axes, or
 * carry a proper pivot.
 *
 * Three stages are kept **distinct**, in the canonical pipeline order, so refining one later never
 * silently disturbs another (the usual cause of a model "jumping" when registration is recomputed):
 *
 *  1. [base] — a [PlacementStageKind.COORDINATE_CONVERSION]: model-local coordinates → the working
 *     (anchor East-Up-South) frame. It folds the renderer's auto-normalisation, origin preset, scale
 *     and the 180°-about-Up flip into one [Affine3] (`diag(-eff, eff, -eff)·T(-anchorPoint)`), exactly
 *     the matrix [io.github.pennstatecs.geokit.ar.model.ModelCorrectionMatrix.base] produces.
 *  2. [adjustment] — a [PlacementStageKind.PHYSICAL_ADJUSTMENT]: the deliberate move of the model
 *     relative to the frame (the user's or designer's placement), as a [PivotAdjustment] carrying a
 *     proper 3D quaternion rotation, a uniform scale and a 3D translation about a pivot.
 *  3. [registrationCorrection] — a [PlacementStageKind.COORDINATE_CONVERSION]: a refinement of where
 *     the frame is believed to be (registration), as a rigid [RigidTransform3].
 *
 * ## Conventions (fixed by the GeoKit library; see the Phase 2 integration report)
 * - **Frame:** the working frame is the anchor's East-Up-South frame — east = +X, up = +Y,
 *   north = −Z ([ArFrames]). The anchor point sits at the working-frame origin (the base places the
 *   model's chosen anchor point there), so the physical rotation pivots about the origin by default.
 * - **Rotation:** a [Rotation3] unit quaternion is authoritative (scalar-first, non-negative `w`).
 *   Euler yaw/pitch/roll are produced only for display/input ([displayEulerDeg], [fromDisplayEulerDeg])
 *   via the EUS intrinsic Y-X″-Z‴ sequence; they are never stored or accumulated.
 * - **Composition:** right-to-left; `composite` applies [base] first, then [adjustment], then
 *   [registrationCorrection].
 * - **Renderer boundary:** column-major `float[16]` ([rendererColumnMajor]); only here does the
 *   double-precision chain narrow to float.
 *
 * Instances are immutable; every operation returns a new placement.
 */
class AuthoritativePlacement private constructor(
    /** Model-local → working-frame coordinate conversion (normalisation, origin, scale, 180°Up flip). */
    val base: Affine3,
    /** The deliberate physical move of the model in the working frame. */
    val adjustment: PivotAdjustment,
    /** The registration refinement of the frame (identity when not yet registered). */
    val registrationCorrection: RigidTransform3,
    /** The target-frame point the working frame is expressed relative to (origin for anchor-local AR). */
    val workingOrigin: TargetPosition,
) {

    /** The staged GeoKit pipeline backing this placement; also the source of rebasing and tracing. */
    val pipeline: ModelPlacementPipeline by lazy {
        ModelPlacementPipeline(
            workingOrigin,
            listOf(
                // The base enters the working frame, so it is the GEOREFERENCING stage for rebasing.
                PlacementStage("base", PlacementStageRole.GEOREFERENCING, base),
                PlacementStage("adjustment", PlacementStageRole.MODEL_ADJUSTMENT, adjustment.toAffine()),
                PlacementStage("registration", PlacementStageRole.REGISTRATION_CORRECTION, Affine3.of(registrationCorrection)),
            ),
        )
    }

    /** Model-local → working-frame composite (relative to [workingOrigin]). */
    val composite: Affine3 get() = pipeline.composite

    /** The physical adjustment alone (the saved + session move), for move preview and diagnostics. */
    val physicalComposite: Affine3 get() = pipeline.compositeOf(PlacementStageKind.PHYSICAL_ADJUSTMENT)

    /** The full correction the renderer applies on top of the anchor world matrix, column-major float[16]. */
    fun rendererColumnMajor(): FloatArray {
        val m = composite.homogeneousColumnMajor()
        return FloatArray(16) { m[it].toFloat() }
    }

    /** A model-local point expressed in the working (anchor EUS) frame. */
    fun modelPointToWorking(local: Vector3): Vector3 = composite.applyPoint(local)

    // ── Absolute operations (replace the adjustment) ──────────────────────────────────────────────

    /** This placement with the physical adjustment replaced outright. */
    fun withAdjustment(newAdjustment: PivotAdjustment): AuthoritativePlacement =
        AuthoritativePlacement(base, newAdjustment, registrationCorrection, workingOrigin)

    /** This placement with the registration refinement replaced outright. */
    fun withRegistrationCorrection(correction: RigidTransform3): AuthoritativePlacement =
        AuthoritativePlacement(base, adjustment, correction, workingOrigin)

    // ── Incremental operations (compose onto the existing adjustment, in the working frame) ───────

    /** Apply [delta] after the current adjustment (frame-side increment): new = delta ∘ current. */
    fun applyIncrement(delta: PivotAdjustment): AuthoritativePlacement = withAdjustment(adjustment.then(delta))

    /** Translate the whole model by metres east/north/up (converted to the EUS working frame). */
    fun translatedEnu(eastM: Double, northM: Double, upM: Double): AuthoritativePlacement {
        val d = ArFrames.enuToAnchor(eastM, northM, upM)
        return applyIncrement(PivotAdjustment(adjustment.pivot, translation = Vector3(d[0], d[1], d[2])))
    }

    /** Rotate the model by [rotation] about [pivot] (working frame). */
    fun rotatedAboutPivot(pivot: Vector3, rotation: Rotation3): AuthoritativePlacement =
        applyIncrement(PivotAdjustment(pivot, rotation = rotation))

    /** Uniformly scale the model by [scale] (> 0) about [pivot] (working frame). */
    fun scaledAboutPivot(pivot: Vector3, scale: Double): AuthoritativePlacement =
        applyIncrement(PivotAdjustment(pivot, scale = scale))

    /** The physical adjustment that exactly undoes the current one (same pivot). */
    fun inverseAdjustment(): PivotAdjustment = adjustment.inverse()

    // ── Rebasing ──────────────────────────────────────────────────────────────────────────────────

    /**
     * The same placement expressed about another working origin — every model point keeps its absolute
     * target position. Lets the working frame follow a projected/ECEF site origin without losing
     * site-sized precision.
     */
    fun withWorkingOrigin(newOrigin: TargetPosition): AuthoritativePlacement {
        val byName = pipeline.withWorkingOrigin(newOrigin).stages.associateBy { it.name }
        val newBase = byName.getValue("base").map
        // Conjugating the physical adjustment by a translation leaves it a similarity (same rotation
        // and scale, shifted translation), so it maps back to a PivotAdjustment about the same pivot.
        val newAdjustment = byName.getValue("adjustment").map.toSimilarity()
            ?.let { PivotAdjustment.fromSimilarity(it, adjustment.pivot) } ?: adjustment
        val newReg = RigidTransform3.fromHomogeneousRowMajor(byName.getValue("registration").map.homogeneousRowMajor())
        return AuthoritativePlacement(newBase, newAdjustment, newReg, newOrigin)
    }

    // ── Euler display / input (never the source of truth) ─────────────────────────────────────────

    /**
     * The adjustment rotation as display yaw/pitch/roll **degrees** (EUS intrinsic Y-X-Z: yaw about Up,
     * pitch about East, roll about South). For showing/editing an angle in the UI only.
     */
    fun displayEulerDeg(): Triple<Double, Double, Double> {
        val e = adjustment.rotation.toEuler(EUS_YAW_PITCH_ROLL)
        return Triple(Math.toDegrees(e.first), Math.toDegrees(e.second), Math.toDegrees(e.third))
    }

    override fun toString(): String =
        "AuthoritativePlacement(base=$base, adjustment=$adjustment, registration=$registrationCorrection, origin=$workingOrigin)"

    companion object {
        /** EUS yaw-pitch-roll: yaw about Up (Y), pitch about East (X), roll about South (Z); intrinsic. */
        val EUS_YAW_PITCH_ROLL: EulerSequence = EulerSequence(Axis.Y, Axis.X, Axis.Z, intrinsic = true)

        /** Working origin for anchor-local AR: the anchor is the origin of the working frame. */
        val ANCHOR_WORKING_ORIGIN: TargetPosition = TargetPosition(0.0, 0.0, 0.0)

        /** A rotation quaternion from EUS display yaw/pitch/roll **degrees**. */
        fun fromDisplayEulerDeg(yawDeg: Double, pitchDeg: Double, rollDeg: Double): Rotation3 =
            Rotation3.fromEuler(
                EUS_YAW_PITCH_ROLL,
                Math.toRadians(yawDeg), Math.toRadians(pitchDeg), Math.toRadians(rollDeg),
            )

        /**
         * Build the authoritative placement from the legacy scalar [ModelPlacement] plus the model
         * [bounds] and the renderer's [globalScale], reproducing the current renderer composition
         * exactly (see [rendererColumnMajor]; pinned by AuthoritativePlacementParityTest). This is the
         * bridge used while callers migrate off [ModelPlacement]; the legacy resolution helpers
         * ([ModelBounds.resolveOffsets], [ModelTransform.nudge], [ModelTransform.normalizationScale])
         * are reused verbatim so there is no divergence.
         */
        fun fromLegacy(
            placement: ModelPlacement,
            bounds: ModelBounds,
            globalScale: Float,
            maxHalfExtent: Float = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f,
        ): AuthoritativePlacement {
            val ns = ModelTransform.normalizationScale(maxHalfExtent)
            val eff = (ns * placement.scale * globalScale).toDouble()
            val offsets = bounds.resolveOffsets(
                placement.placementOrigin,
                Vec3(placement.originOffsetXM, placement.originOffsetYM, placement.originOffsetZM),
                placement.verticalOffsetM,
            )
            val ap = offsets.anchorPoint
            // cm = diag(-eff, eff, -eff) · T(-anchorPoint) = R(180°Up) · S(eff) · T(-anchorPoint).
            val base = Affine3(
                doubleArrayOf(-eff, 0.0, 0.0, 0.0, eff, 0.0, 0.0, 0.0, -eff),
                Vector3(eff * ap.x, -eff * ap.y, eff * ap.z),
            )
            val nudge = ModelTransform.nudge(offsets, placement)
            val rotation = fromDisplayEulerDeg(
                placement.yawDeg.toDouble(), placement.pitchDeg.toDouble(), placement.rollDeg.toDouble(),
            )
            val adjustment = PivotAdjustment(
                pivot = Vector3.ZERO,
                rotation = rotation,
                scale = 1.0,
                translation = Vector3(nudge.x.toDouble(), nudge.y.toDouble(), nudge.z.toDouble()),
            )
            return AuthoritativePlacement(base, adjustment, RigidTransform3.IDENTITY, ANCHOR_WORKING_ORIGIN)
        }

        /** A placement with the given coordinate-conversion [base] and no physical move or registration. */
        fun ofBase(base: Affine3, workingOrigin: TargetPosition = ANCHOR_WORKING_ORIGIN): AuthoritativePlacement =
            AuthoritativePlacement(base, PivotAdjustment(Vector3.ZERO), RigidTransform3.IDENTITY, workingOrigin)
    }
}
