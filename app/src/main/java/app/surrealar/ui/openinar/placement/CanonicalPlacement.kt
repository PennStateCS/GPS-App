package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.SimilarityTransform3
import io.github.pennstatecs.geokit.geometry.Vector3

/**
 * The canonical, durable model placement (Phase 2, Milestone B) — the single source of truth that is
 * actually persisted, reconstructed and used by the application.
 *
 * It is the operator's/designer's deliberate **physical adjustment** of the model relative to the AR
 * working frame, as one GeoKit [SimilarityTransform3]: a proper unit-quaternion [rotation], a uniform
 * positive [scale] and a [translation]. It carries no quaternion or matrix mathematics of its own.
 *
 * ## Frame and conventions (fixed; see §3/§19 of the Phase 2 integration report)
 * The adjustment is expressed **entirely in the AR anchor working frame, which is East-Up-South (EUS)**:
 * east = +X, up = +Y, north = −Z ([ArFrames]). This is deliberately the frame the renderer consumes, so
 * the golden render path performs **zero** basis conversion; ENU ⇄ EUS conversion happens exactly once,
 * at the ENU boundaries — operator move input ([applyMove]) and registration — never on the render path.
 * The eight durable fields ([Columns]) are stored in this one convention, so a placement is never written
 * in one frame and read in another.
 *
 * ## What this is NOT
 * - It is **not** the renderer matrix: the model-local → working-frame *base* (auto-normalisation, origin
 *   preset, the global/render scale and the 180°-about-Up flip) is **derived at runtime** from the model
 *   bounds and the retained origin metadata, never persisted. [AuthoritativePlacement.fromCanonical]
 *   combines this durable adjustment with that derived base to produce the renderer transform.
 * - It does **not** store a pivot. A pivot is an operator-selected manipulation reference used to build an
 *   increment, not an intrinsic property of an absolute similarity; the absolute adjustment is pivot-free.
 * - Euler yaw/pitch/roll are **display/input only** ([displayEulerDeg]); the quaternion is authoritative.
 *
 * Instances are immutable; every operation returns a new placement.
 */
class CanonicalPlacement private constructor(
    /** The operator rotation in the EUS working frame (unit quaternion, scalar-first, non-negative w). */
    val rotation: Rotation3,
    /** The uniform physical scale (> 0). Formerly the per-coordinate `modelScale`, no longer folded into normalisation. */
    val scale: Double,
    /** The operator "move model" translation in EUS metres (x = east, y = up, z = −north). */
    val translation: Vector3,
) {

    /** The physical adjustment as a GeoKit similarity: p′ = s·R·p + t, in the working frame. */
    val similarity: SimilarityTransform3 get() = SimilarityTransform3(scale, rotation, translation)

    /** The physical adjustment about the working-frame origin, for [AuthoritativePlacement]. */
    fun adjustment(): PivotAdjustment = PivotAdjustment(Vector3.ZERO, rotation, scale, translation)

    /** True when this changes nothing (identity rotation, unit scale, zero translation). */
    val isIdentity: Boolean
        get() = rotation == Rotation3.IDENTITY && scale == 1.0 && translation == Vector3.ZERO

    /**
     * Apply a button/registration move increment — metres east/north/up and a yaw change (degrees) — and
     * return the new canonical placement. This reproduces the legacy `ModelPlacement + ModelMove` semantics
     * **exactly**: the yaw change is the outermost rotation (`Ry(Δyaw) · R`) and the translation is applied
     * outermost in the working frame (`t + enuToAnchor(Δe, Δn, Δu)`); scale is unchanged. For the yaw-only
     * registration and the existing move controls this is identical to the old scalar accumulation, but it
     * composes a proper rotation instead of accumulating a Euler angle, so it generalises to a full
     * orientation without drift.
     */
    fun applyMove(move: ModelMove): CanonicalPlacement {
        if (move.isZero) return this
        require(listOf(move.eastM, move.northM, move.upM, move.yawDeg).all { it.isFinite() }) { "Move must be finite" }
        val d = ArFrames.enuToAnchor(move.eastM.toDouble(), move.northM.toDouble(), move.upM.toDouble())
        val yaw = AuthoritativePlacement.fromDisplayEulerDeg(move.yawDeg.toDouble(), 0.0, 0.0)
        return CanonicalPlacement(yaw * rotation, scale, translation + Vector3(d[0], d[1], d[2]))
    }

    /** This placement with the rotation, scale or translation replaced outright (an absolute edit). */
    fun with(
        rotation: Rotation3 = this.rotation,
        scale: Double = this.scale,
        translation: Vector3 = this.translation,
    ): CanonicalPlacement = of(rotation, scale, translation)

    /**
     * The rotation as display yaw/pitch/roll **degrees** (EUS intrinsic Y-X-Z: yaw about Up, pitch about
     * East, roll about South). For showing or seeding an editable angle in the UI only — never stored.
     */
    fun displayEulerDeg(): Triple<Double, Double, Double> {
        val e = rotation.toEuler(AuthoritativePlacement.EUS_YAW_PITCH_ROLL)
        return Triple(Math.toDegrees(e.first), Math.toDegrees(e.second), Math.toDegrees(e.third))
    }

    /** The eight durable field values, EUS frame — the exact shape written to Room and the recovery artifacts. */
    fun toColumns(): Columns = Columns(
        quatW = rotation.w, quatX = rotation.x, quatY = rotation.y, quatZ = rotation.z,
        scale = scale, eastUpSouthXM = translation.x, eastUpSouthYM = translation.y, eastUpSouthZM = translation.z,
    )

    override fun equals(other: Any?): Boolean =
        other is CanonicalPlacement && rotation == other.rotation && scale == other.scale && translation == other.translation

    override fun hashCode(): Int = listOf(rotation, scale, translation).hashCode()

    override fun toString(): String = "CanonicalPlacement(rotation=$rotation, scale=$scale, translation=$translation)"

    /** The durable persisted fields, all in the EUS working frame. */
    data class Columns(
        val quatW: Double, val quatX: Double, val quatY: Double, val quatZ: Double,
        val scale: Double,
        val eastUpSouthXM: Double, val eastUpSouthYM: Double, val eastUpSouthZM: Double,
    )

    /**
     * The outcome of reading a row's eight durable placement columns (Milestone B5, §9). The states are
     * kept distinct so an invalid or torn record can never silently masquerade as an unwritten one and
     * fall through to a made-up placement:
     *  - [Present] — all eight columns are set and describe a valid similarity (the live placement);
     *  - [Absent] — none is set: the placement was never written, so the caller inherits the model
     *    default (an intentionally-unassigned placement, not an error);
     *  - [Incomplete] — some are set and some are not: a partial/torn write, which is a data-integrity
     *    fault and must be surfaced, never resolved to a placement;
     *  - [Invalid] — all are set but the stored transform is not a usable similarity (non-finite or
     *    zero-norm quaternion, non-positive or non-finite scale, non-finite translation), likewise a
     *    fault to surface, never silently reinterpreted.
     */
    sealed interface ColumnState {
        data class Present(val placement: CanonicalPlacement) : ColumnState
        object Absent : ColumnState
        data class Incomplete(val presentCount: Int) : ColumnState
        data class Invalid(val reason: String) : ColumnState
    }

    companion object {
        /** The no-op placement: identity rotation, unit scale, no translation. */
        val IDENTITY: CanonicalPlacement = CanonicalPlacement(Rotation3.IDENTITY, 1.0, Vector3.ZERO)

        /** A validated placement; throws for a non-finite or non-positive scale or a non-finite translation. */
        fun of(rotation: Rotation3, scale: Double, translation: Vector3): CanonicalPlacement {
            require(scale.isFinite() && scale > 0.0) { "Scale must be finite and positive" }
            require(translation.x.isFinite() && translation.y.isFinite() && translation.z.isFinite()) { "Translation must be finite" }
            return CanonicalPlacement(rotation, scale, translation)
        }

        /**
         * The canonical placement equivalent to a fully-resolved legacy [placement] (per-coordinate override
         * → model default already applied by `PlacementResolution.resolve`). Used by the Room migration and
         * the first save to snapshot the exact current physical placement:
         *  - rotation = EUS yaw/pitch/roll ([AuthoritativePlacement.fromDisplayEulerDeg]),
         *  - scale = the operator `scale` (pulled out of renderer normalisation; see [AuthoritativePlacement.fromCanonical]),
         *  - translation = `enuToAnchor(moveEast, moveNorth, moveUp)`.
         *
         * The origin nudge, anchor point and normalisation stay in the derived base — they are reconstructed
         * from the retained origin metadata at render time, not frozen here.
         */
        fun fromResolved(placement: ModelPlacement): CanonicalPlacement {
            val r = AuthoritativePlacement.fromDisplayEulerDeg(
                placement.yawDeg.toDouble(), placement.pitchDeg.toDouble(), placement.rollDeg.toDouble(),
            )
            val d = ArFrames.enuToAnchor(
                placement.moveEastM.toDouble(), placement.moveNorthM.toDouble(), placement.moveUpM.toDouble(),
            )
            return of(r, placement.scale.toDouble(), Vector3(d[0], d[1], d[2]))
        }

        /**
         * Read and classify the durable fields into a [ColumnState] (Milestone B5, §9) — the single
         * place the eight columns are validated. [Rotation3] already rejects a non-finite or zero-norm
         * quaternion and [of] a non-positive/non-finite scale or non-finite translation, so a thrown
         * message is the invalidity reason; nothing here re-implements quaternion or matrix maths.
         */
        fun readColumns(
            quatW: Double?, quatX: Double?, quatY: Double?, quatZ: Double?,
            scale: Double?,
            eastUpSouthXM: Double?, eastUpSouthYM: Double?, eastUpSouthZM: Double?,
        ): ColumnState {
            val fields = listOf(quatW, quatX, quatY, quatZ, scale, eastUpSouthXM, eastUpSouthYM, eastUpSouthZM)
            val present = fields.count { it != null }
            if (present == 0) return ColumnState.Absent
            if (present < fields.size) return ColumnState.Incomplete(present)
            return runCatching {
                val rotation = Rotation3.fromQuaternion(quatW!!, quatX!!, quatY!!, quatZ!!)
                of(rotation, scale!!, Vector3(eastUpSouthXM!!, eastUpSouthYM!!, eastUpSouthZM!!))
            }.fold(
                onSuccess = { ColumnState.Present(it) },
                onFailure = { ColumnState.Invalid(it.message ?: "invalid canonical transform") },
            )
        }

        /**
         * The valid placement held by the eight fields, or null for any non-[ColumnState.Present] state
         * (absent, incomplete or invalid). Use this only where "fall back to deriving the placement" is
         * the correct response to a missing record — the one-time migration freeze and the first-save
         * base reconstruction. The runtime read path uses [readColumns] so a torn or corrupt record is
         * surfaced rather than silently reinterpreted.
         */
        fun fromColumns(
            quatW: Double?, quatX: Double?, quatY: Double?, quatZ: Double?,
            scale: Double?,
            eastUpSouthXM: Double?, eastUpSouthYM: Double?, eastUpSouthZM: Double?,
        ): CanonicalPlacement? =
            (readColumns(quatW, quatX, quatY, quatZ, scale, eastUpSouthXM, eastUpSouthYM, eastUpSouthZM)
                as? ColumnState.Present)?.placement
    }
}
