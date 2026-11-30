package app.surrealar.data.local.dao

import androidx.lifecycle.LiveData
import androidx.room.*
import app.surrealar.data.local.entity.CoordinateEntity
import kotlinx.coroutines.flow.Flow

/**
 * Room access to the `coordinates` table. Reads return [CoordinateEntity] rows; mapping to domain `Coordinate` happens in the repository, not here. Observed
 * queries (`LiveData`/`Flow`) emit on every table change. Note the bulk and delete operations
 * (`deleteByIds`, etc.) — they are unconditional, so callers own the confirm/undo policy.
 */
@Dao
interface CoordinateDao {
    // --- Core retrieval ---
    @Query("SELECT * FROM coordinates ORDER BY timestamp DESC")
    fun getAllCoordinates(): LiveData<List<CoordinateEntity>>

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

    /** Replaces the whole table in one transaction: if any insert fails, the old rows stay. */
    @Transaction
    suspend fun replaceAll(coordinates: List<CoordinateEntity>) {
        deleteAll()
        insertAll(coordinates)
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
