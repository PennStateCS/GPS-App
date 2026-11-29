package app.surrealar.data.local.dao

import androidx.lifecycle.LiveData
import androidx.room.*
import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import kotlinx.coroutines.flow.Flow

/**
 * Room access to the `coordinates` table. Reads return [CoordinateEntity] rows (or projections such
 * as [RtkStatusCount]); mapping to domain `Coordinate` happens in the repository, not here. Observed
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
    @Query("SELECT * FROM coordinates ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<CoordinateEntity>

    @Query("SELECT * FROM coordinates WHERE timestamp BETWEEN :startMs AND :endMs ORDER BY timestamp DESC")
    suspend fun getBetween(startMs: Long, endMs: Long): List<CoordinateEntity>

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

    @Query("DELETE FROM coordinates WHERE timestamp < :olderThanMs")
    suspend fun deleteOlderThan(olderThanMs: Long)

    // --- Enum-typed filters (updated) ---
    @Query("SELECT * FROM coordinates WHERE rtkStatus = :rtk ORDER BY timestamp DESC")
    suspend fun getByRtkStatus(rtk: RtkStatus): List<CoordinateEntity>

    @Query("SELECT * FROM coordinates WHERE hdop IS NULL OR hdop <= :maxHdop ORDER BY timestamp DESC")
    suspend fun getWithMaxHdop(maxHdop: Double): List<CoordinateEntity>

    @Query("SELECT rtkStatus AS status, COUNT(*) AS count FROM coordinates GROUP BY rtkStatus")
    suspend fun countByRtkStatus(): List<RtkStatusCount>

    /**
     * Returns the number of coordinates linked to [modelId], via the explicit modelId column
     * (v10+) or the legacy icon = "model:<id>" convention.
     */
    @Query("SELECT COUNT(*) FROM coordinates WHERE modelId = :modelId OR icon = 'model:' || :modelId")
    suspend fun countByModelId(modelId: String): Int

    @Query("SELECT * FROM coordinates WHERE name LIKE '%' || :query || '%' ORDER BY timestamp DESC")
    suspend fun searchByName(query: String): List<CoordinateEntity>

    @Query("SELECT * FROM coordinates WHERE horizontalAccuracyM IS NOT NULL AND horizontalAccuracyM <= :maxAccuracyM ORDER BY timestamp DESC")
    suspend fun getWithMaxAccuracy(maxAccuracyM: Double): List<CoordinateEntity>

    @Update
    suspend fun updateAll(coordinates: List<CoordinateEntity>)

    @Query("DELETE FROM coordinates WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)
}

/** Aggregate projection: how many stored coordinates have each [RtkStatus]. [status] is null for rows whose status was never recorded. */
data class RtkStatusCount(
    val status: RtkStatus?,   // now typed
    val count: Int
)
