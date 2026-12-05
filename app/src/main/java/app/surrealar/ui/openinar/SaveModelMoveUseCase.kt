package app.surrealar.ui.openinar

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.repository.CoordinateRepository
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.CanonicalWriteBase
import app.surrealar.ui.openinar.placement.canonicalWriteBase
import io.github.pennstatecs.geokit.ar.model.ModelMove
import javax.inject.Inject

/**
 * Saves a move made in AR onto the point: the session [ModelMove] (a shift east/north/up plus a yaw
 * change) is composed onto the point's authoritative canonical placement. The point's latitude,
 * longitude and altitude are never touched.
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
        nowMs:Long,generation:String,
        baseCanonical:CanonicalPlacement = baseCanonicalOf(expected)):CoordinateRepository.PlacementReceipt {
        val transform: (Coordinate) -> Coordinate = { current ->
            check(current==expected) { "Stored point changed; placement save refused" }
            check(current.updatedAt < Long.MAX_VALUE) { "Coordinate revision exhausted" }
            require(listOf(move.eastM,move.northM,move.upM,move.yawDeg).all { it.isFinite() })
            applyMove(current,move,maxOf(nowMs,current.updatedAt+1),baseCanonical)
        }
        return repository.commitPlacementInGeneration(operationId,expected.id,generation,transform)
    }

    internal companion object {
        /**
         * [c] with [move] composed onto its canonical placement; latitude, longitude and altitude are
         * copied unchanged. The eight canonical columns are the one authority: the move is composed onto
         * [baseCanonical] (a proper rotation + translation about the working frame, generalising past the
         * old yaw-only scalar accumulation).
         */
        fun applyMove(c: Coordinate, move: ModelMove, nowMs: Long, baseCanonical: CanonicalPlacement): Coordinate {
            val canonical = baseCanonical.applyMove(move).toColumns()
            return c.copy(
                modelQuatW = canonical.quatW, modelQuatX = canonical.quatX,
                modelQuatY = canonical.quatY, modelQuatZ = canonical.quatZ,
                modelAdjScale = canonical.scale,
                modelAdjEusXM = canonical.eastUpSouthXM, modelAdjEusYM = canonical.eastUpSouthYM,
                modelAdjEusZM = canonical.eastUpSouthZM,
                updatedAt = nowMs,
            )
        }

        /**
         * The authoritative base placement for [c]: its durable canonical columns when present, the
         * identity when none was ever written (nothing to compose onto). A torn or invalid record is
         * **refused** (§7) — the move is never composed onto a silently reconstructed base — which surfaces
         * as a failed save, consistent with the other integrity checks in [saveJournaled]. Production
         * supplies a model-aware base explicitly (so an unassigned placement inherits the model default);
         * this default serves callers that have only the row, such as unit tests, which set the canonical
         * columns they intend to compose onto.
         */
        fun baseCanonicalOf(c: Coordinate): CanonicalPlacement =
            when (val b = c.canonicalWriteBase { CanonicalPlacement.IDENTITY }) {
                is CanonicalWriteBase.Usable -> b.placement
                is CanonicalWriteBase.Rejected ->
                    throw IllegalStateException("Placement save refused: stored placement is ${b.reason}")
            }
    }
}
