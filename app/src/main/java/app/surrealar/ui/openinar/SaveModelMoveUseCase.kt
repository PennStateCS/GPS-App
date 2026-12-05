package app.surrealar.ui.openinar

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.repository.CoordinateRepository
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import javax.inject.Inject
import io.github.pennstatecs.geokit.ar.model.PlacementResolution
import kotlin.math.roundToLong

/**
 * Saves a move made in AR onto the point: the session [ModelMove] is added to the offset already
 * stored (modelMoveEastM / NorthM / UpM) and a yaw change sets modelYawDeg. The point's latitude,
 * longitude and altitude are never touched. Offsets back at zero are stored as null (not moved).
 *
 * The only persistence path is a guarded database transaction with a durable operation receipt
 * ([CoordinateRepository.commitPlacementInGeneration]). A stale expected row is refused; replay of a committed
 * operation returns its receipt without applying the move again.
 */
class SaveModelMoveUseCase @Inject constructor(private val repository: CoordinateRepository) {

    internal suspend fun registrationGeneration(): String = repository.registrationGeneration()

    internal suspend fun receipt(operationId:String) = repository.placementReceipt(operationId)

    /**
     * The receipt and the guarded placement update are committed together. [baseCanonical] is the
     * authoritative placement the move composes onto; production passes the model-aware base derived
     * from the point being saved (so model-default scale/orientation is honoured), while the default
     * reconstructs it from the row itself for callers that have only the row (unit tests).
     */
    internal suspend fun saveJournaled(operationId:String,expected:Coordinate,move:ModelMove,
        fallbackYawDeg:Float,nowMs:Long,generation:String,
        baseCanonical:CanonicalPlacement = baseCanonicalOf(expected)):CoordinateRepository.PlacementReceipt {
        val transform: (Coordinate) -> Coordinate = { current ->
            check(current==expected) { "Stored point changed; placement save refused" }
            check(current.updatedAt < Long.MAX_VALUE) { "Coordinate revision exhausted" }
            require(listOf(move.eastM,move.northM,move.upM,move.yawDeg).all { it.isFinite() })
            applyMove(current,move,fallbackYawDeg,maxOf(nowMs,current.updatedAt+1),baseCanonical)
        }
        return repository.commitPlacementInGeneration(operationId,expected.id,generation,transform)
    }

    internal companion object {
        /**
         * [c] with [move] composed onto its placement; latitude, longitude and altitude are copied
         * unchanged. The **canonical** columns are the authority: the move is composed onto
         * [baseCanonical] (a proper rotation + translation, generalising past yaw-only). The legacy
         * scalar fields are written as a consistent mirror so the not-yet-migrated serializers and
         * backup keep working; a later slice drops them once those read the canonical columns directly.
         */
        fun applyMove(c: Coordinate, move: ModelMove, fallbackYawDeg: Float, nowMs: Long,
                      baseCanonical: CanonicalPlacement): Coordinate {
            val canonical = baseCanonical.applyMove(move).toColumns()
            return c.copy(
                // Authoritative durable placement (DB v18+).
                modelQuatW = canonical.quatW, modelQuatX = canonical.quatX,
                modelQuatY = canonical.quatY, modelQuatZ = canonical.quatZ,
                modelAdjScale = canonical.scale,
                modelAdjEusXM = canonical.eastUpSouthXM, modelAdjEusYM = canonical.eastUpSouthYM,
                modelAdjEusZM = canonical.eastUpSouthZM,
                // Legacy scalar mirror (transitional).
                modelMoveEastM = total(c.modelMoveEastM, move.eastM),
                modelMoveNorthM = total(c.modelMoveNorthM, move.northM),
                modelMoveUpM = total(c.modelMoveUpM, move.upM),
                modelYawDeg = if (move.yawDeg == 0f) c.modelYawDeg
                              else addYaw(c.modelYawDeg, fallbackYawDeg, move.yawDeg),
                updatedAt = nowMs,
            )
        }

        /**
         * The authoritative base placement for [c]: its durable canonical columns when present,
         * otherwise a best-effort reconstruction from the legacy scalar fields using hard defaults.
         * Production supplies a model-aware base (so a null per-coordinate scale/orientation inherits
         * the model default); this serves callers that have only the row, such as unit tests.
         */
        fun baseCanonicalOf(c: Coordinate): CanonicalPlacement =
            CanonicalPlacement.fromColumns(
                c.modelQuatW, c.modelQuatX, c.modelQuatY, c.modelQuatZ,
                c.modelAdjScale, c.modelAdjEusXM, c.modelAdjEusYM, c.modelAdjEusZM,
            ) ?: CanonicalPlacement.fromResolved(ModelPlacement(
                scale = (c.modelScale?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0).toFloat(),
                yawDeg = (c.modelYawDeg?.takeIf { it.isFinite() } ?: 0.0).toFloat(),
                pitchDeg = (c.modelPitchDeg?.takeIf { it.isFinite() } ?: 0.0).toFloat(),
                rollDeg = (c.modelRollDeg?.takeIf { it.isFinite() } ?: 0.0).toFloat(),
                moveEastM = (c.modelMoveEastM ?: 0.0).toFloat(),
                moveNorthM = (c.modelMoveNorthM ?: 0.0).toFloat(),
                moveUpM = (c.modelMoveUpM ?: 0.0).toFloat(),
            ))

        /** Round a changed axis to the millimetre and preserve untouched stored values. */
        fun total(saved: Double?, sessionM: Float): Double? {
            if (sessionM == 0f) return saved
            val mm = (((saved ?: 0.0) + sessionM) * 1000.0).roundToLong()
            return if (mm == 0L) null else mm / 1000.0
        }

        /** Preserve stored Double precision; only the session delta and fallback are Float.
         * Use the same invalid-value fallback as the placement resolver. Reduce each angle
         * before addition so even large legacy angles cannot swallow a small correction.
         * No decimal quantization: manual turn increments are an editing policy, not storage.
         */
        fun addYaw(saved: Double?, fallbackYawDeg: Float, sessionYawDeg: Float): Double {
            require(sessionYawDeg.isFinite()) { "Yaw correction must be finite" }
            val base = PlacementResolution.finite(saved, fallbackYawDeg.toDouble())
            return normalizeDeg(normalizeDeg(base) + normalizeDeg(sessionYawDeg.toDouble()))
        }

        /** Degrees in (-180, 180], canonical positive zero, with no rounding step. */
        fun normalizeDeg(deg: Double): Double {
            require(deg.isFinite()) { "Yaw must be finite" }
            return io.github.pennstatecs.geokit.heading.HeadingMath.normalize180(deg)
        }
    }
}
