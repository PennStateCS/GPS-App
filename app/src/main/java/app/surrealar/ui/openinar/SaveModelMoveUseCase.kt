package app.surrealar.ui.openinar

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.repository.CoordinateRepository
import io.github.pennstatecs.geokit.ar.model.ModelMove
import javax.inject.Inject
import io.github.pennstatecs.geokit.ar.model.PlacementResolution
import kotlin.math.roundToLong

/**
 * Saves a move made in AR onto the point: the session [ModelMove] is added to the offset already
 * stored (modelMoveEastM / NorthM / UpM) and a yaw change sets modelYawDeg. The point's latitude,
 * longitude and altitude are never touched. Offsets back at zero are stored as null (not moved).
 *
 * The read-add-write runs in one database transaction ([CoordinateRepository.updateById]), so two
 * saves can't lose each other's offset, and a failed save leaves the stored point unchanged.
 */
class SaveModelMoveUseCase @Inject constructor(private val repository: CoordinateRepository) {

    /**
     * @param fallbackYawDeg the yaw the model renders with when the point has no yaw of its own (the
     *   model's default), so a twist is saved relative to what the user saw. A point that already
     *   has a yaw gets the twist added to the stored value, read inside the transaction.
     * @return the saved coordinate.
     */
    suspend operator fun invoke(coordinateId: String, move: ModelMove, fallbackYawDeg: Float, nowMs: Long = System.currentTimeMillis()): Coordinate =
        repository.updateById(coordinateId) { c -> applyMove(c, move, fallbackYawDeg, nowMs) } ?: error("Point not found")

    /** Guarded write for a journaled adjustment. The comparison and mutation are in the same
     * Room transaction; an obsolete or already applied request cannot add the correction again.
     * This is a compare-and-set guard, not a durable operation receipt.
     */
    internal suspend fun saveIfUnchanged(expected: Coordinate, move: ModelMove,
        fallbackYawDeg: Float, nowMs: Long): Coordinate =
        repository.updateById(expected.id) { current ->
            check(current == expected) { "Stored point changed; placement save refused" }
            check(current.updatedAt < Long.MAX_VALUE) { "Coordinate revision exhausted" }
            require(listOf(move.eastM,move.northM,move.upM,move.yawDeg).all { it.isFinite() })
            applyMove(current,move,fallbackYawDeg,maxOf(nowMs,current.updatedAt+1))
        } ?: error("Point not found")

    internal suspend fun receipt(operationId:String) = repository.placementReceipt(operationId)

    /** The receipt and the guarded placement update are committed together. */
    internal suspend fun saveJournaled(operationId:String,expected:Coordinate,move:ModelMove,
        fallbackYawDeg:Float,nowMs:Long):CoordinateRepository.PlacementReceipt =
        repository.commitPlacement(operationId,expected.id) { current ->
            check(current==expected) { "Stored point changed; placement save refused" }
            check(current.updatedAt<Long.MAX_VALUE)
            require(listOf(move.eastM,move.northM,move.upM,move.yawDeg).all { it.isFinite() })
            applyMove(current,move,fallbackYawDeg,maxOf(nowMs,current.updatedAt+1))
        }

    internal companion object {
        /** [c] with [move] added to its model offsets; latitude, longitude and altitude are copied unchanged. */
        fun applyMove(c: Coordinate, move: ModelMove, fallbackYawDeg: Float, nowMs: Long): Coordinate = c.copy(
            modelMoveEastM = total(c.modelMoveEastM, move.eastM),
            modelMoveNorthM = total(c.modelMoveNorthM, move.northM),
            modelMoveUpM = total(c.modelMoveUpM, move.upM),
            modelYawDeg = if (move.yawDeg == 0f) c.modelYawDeg
                          else addYaw(c.modelYawDeg, fallbackYawDeg, move.yawDeg),
            updatedAt = nowMs,
        )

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
            var d = deg % 360.0
            if (d > 180.0) d -= 360.0
            if (d <= -180.0) d += 360.0
            return if (d == 0.0) 0.0 else d
        }
    }
}
