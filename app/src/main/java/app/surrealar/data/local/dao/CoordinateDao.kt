package app.surrealar.data.local.dao

import app.surrealar.domain.model.PlacementOperationId
import androidx.room.*
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.PlacementSaveReceipt
import kotlinx.coroutines.flow.Flow

/**
 * Room access to the `coordinates` table. Reads return [CoordinateEntity] rows; mapping to domain `Coordinate` happens in the repository, not here. Observed
 * queries (`Flow`) emit on every table change. Note the bulk and delete operations
 * (`deleteByIds`, etc.) — they are unconditional, so callers own the confirm/undo policy.
 */
@Dao
interface CoordinateDao {
    // --- Core retrieval ---
    @Query("SELECT * FROM coordinates ORDER BY timestamp DESC")
    suspend fun getAllCoordinatesList(): List<CoordinateEntity>

    // --- Mutations ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(coordinate: CoordinateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(coordinates: List<CoordinateEntity>)

    @Update
    suspend fun update(coordinate: CoordinateEntity)

    @Query("DELETE FROM coordinates")
    suspend fun deleteAll()

    @Query("SELECT token FROM registration_generation WHERE id = 1")
    suspend fun readRegistrationGeneration(): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun writeRegistrationGeneration(row: app.surrealar.data.local.entity.RegistrationGeneration)

    /** Lazy initialization also works for new databases and migrated v16 databases. */
    @Transaction
    suspend fun registrationGeneration(): String {
        val existing = readRegistrationGeneration()
        if (existing != null) return existing
        val token = java.util.UUID.randomUUID().toString()
        writeRegistrationGeneration(app.surrealar.data.local.entity.RegistrationGeneration(1, token))
        return token
    }

    /** Backup merge is a replacement of matching identities, not an ordinary point edit. */
    @Transaction
    suspend fun mergeBackup(coordinates: List<CoordinateEntity>) {
        if (coordinates.isEmpty()) return
        insertAll(coordinates)
        writeRegistrationGeneration(app.surrealar.data.local.entity.RegistrationGeneration(1, java.util.UUID.randomUUID().toString()))
    }

    /** Replaces the whole table in one transaction: if any insert fails, the old rows stay. */
    @Transaction
    suspend fun replaceAll(coordinates: List<CoordinateEntity>) {
        deleteAll()
        insertAll(coordinates)
        writeRegistrationGeneration(app.surrealar.data.local.entity.RegistrationGeneration(1, java.util.UUID.randomUUID().toString()))
    }

    /** Serialize the final absence check and a bounded private-file action against all
     * Room writers, including backup imports. Action must not call Room or suspend.
     * No database rows are modified by this maintenance transaction. */
    @Transaction
    suspend fun whileAnchorAbsent(id: String, action: () -> Boolean): Boolean {
        check(getById(id) == null) { "Anchor exists again; review storage" }
        return action()
    }

    @Query("DELETE FROM coordinates WHERE id = :id")
    suspend fun deleteById(id: String)

    /**
     * Reads row [id], applies [transform] and writes the result back in one transaction, so a
     * concurrent write can't slip in between the read and the write. Returns the written row, or
     * null when there is no such row. If [transform] or the write throws, nothing is changed.
     */
    @Transaction
    suspend fun updateById(id: String, transform: (CoordinateEntity) -> CoordinateEntity): CoordinateEntity? {
        val row = getById(id) ?: return null
        val updated = transform(row)
        require(updated.id == id) { "updateById must not change the id" }
        update(updated)
        return updated
    }

    @Query("SELECT * FROM placement_save_receipts WHERE operationId = :operationId LIMIT 1")
    suspend fun placementSaveReceipt(operationId: String): PlacementSaveReceipt?

    @Query("SELECT COUNT(*) FROM placement_save_receipts")
    suspend fun countPlacementSaveReceipts(): Long

    @Query("SELECT operationId FROM placement_save_receipts WHERE databaseGeneration IS NOT NULL AND databaseGeneration != :generation AND operationId > :after ORDER BY operationId LIMIT :limit")
    suspend fun historicalReceiptIds(generation: String, after: String, limit: Int): List<String>

    @Query("DELETE FROM placement_save_receipts WHERE operationId = :operationId AND databaseGeneration IS NOT NULL AND databaseGeneration != :generation")
    suspend fun deleteHistoricalReceipt(operationId: String, generation: String): Int

    /** Called only under the draft-store maintenance lease, after a complete journal scan.
     * Snapshot generation is rechecked in the same transaction as the bounded deletions. */
    @Transaction
    suspend fun retireHistoricalReceipts(expectedGeneration: String, protectedOperations: Set<String>): Int {
        check(registrationGeneration() == expectedGeneration) { "Database changed during receipt inspection" }
        var removed = 0
        var after=""
        // Bound both inspected rows and deletion count; protected receipts cannot block a
        // later eligible batch within the inspection window.
        repeat(20) {
            val batch=historicalReceiptIds(expectedGeneration,after,500)
            if(batch.isEmpty()) return removed
            for(operation in batch) {
                val generation=PlacementOperationId.generationOf(operation)
                if(operation !in protectedOperations && generation!=null &&
                    generation!=expectedGeneration && placementSaveReceipt(operation)?.databaseGeneration==generation) {
                    removed += deleteHistoricalReceipt(operation,expectedGeneration)
                    if(removed>=1000) return removed
                }
            }
            after=batch.last()
        }
        return removed
    }

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPlacementSaveReceipt(receipt: PlacementSaveReceipt)

    /**
     * Commit a coordinate update and its operation receipt atomically. A retry returns the original
     * receipt without updating the coordinate, even if later saves changed it. The caller owns
     * unique operation IDs and must never reuse an ID for a different adjustment.
     */
    @Transaction
    suspend fun commitPlacementSave(operationId: String, id: String,
        expectedGeneration: String,
        transform: (CoordinateEntity) -> CoordinateEntity): PlacementSaveReceipt {
        check(registrationGeneration() == expectedGeneration) {
            "Coordinate database generation changed"
        }
        PlacementOperationId.requireBound(operationId,expectedGeneration)
        placementSaveReceipt(operationId)?.let {
            require(it.coordinateId == id) { "Operation belongs to another coordinate" }
            require(it.databaseGeneration == expectedGeneration) { "Operation belongs to another or unknown generation" }
            return it
        }
        val row = requireNotNull(getById(id)) { "Point not found" }
        val updated = transform(row)
        require(updated.id == id && updated.updatedAt > row.updatedAt)
        update(updated)
        val receipt = PlacementSaveReceipt(operationId,id,updated.updatedAt,expectedGeneration)
        insertPlacementSaveReceipt(receipt)
        return receipt
    }

    // --- Reactive Flow ---
    @Query("SELECT * FROM coordinates ORDER BY timestamp DESC")
    fun observeAll(): Flow<List<CoordinateEntity>>

    // --- Targeted retrieval ---
    /** WGS84 plotting bounds, including antimeridian-crossing boxes. Returns original rows.
     * Full scan is intentional until a normalized spatial index exists: filtering raw mixed-datum
     * coordinates in SQL can exclude valid candidates before transformation.
     */
    suspend fun getWithinBBox(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double): List<CoordinateEntity> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            app.surrealar.data.repository.mapper.CoordinateSpatialQueries.within(
                getAllCoordinatesList(),minLat,minLon,maxLat,maxLon)
        }

    /** WGS84 query point; rank by ellipsoidal distance in metres, not squared degrees. */
    suspend fun getNearest(lat: Double, lon: Double, limit: Int = 1): List<CoordinateEntity> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            app.surrealar.data.repository.mapper.CoordinateSpatialQueries.nearest(
                getAllCoordinatesList(),lat,lon,limit)
        }

    @Query("SELECT * FROM coordinates WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CoordinateEntity?

    @Query("SELECT COUNT(*) FROM coordinates")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM coordinates")
    fun observeCoordinateCount(): Flow<Int>

    /**
     * Returns the number of coordinates linked to [modelId], via the explicit modelId column
     * (v10+) or the legacy icon = "model:<id>" convention.
     */
    @Query("SELECT COUNT(*) FROM coordinates WHERE modelId = :modelId OR icon = 'model:' || :modelId")
    suspend fun countByModelId(modelId: String): Int

    @Update
    suspend fun updateAll(coordinates: List<CoordinateEntity>)

    @Query("DELETE FROM coordinates WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}
