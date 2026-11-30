package app.surrealar.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.surrealar.data.local.dao.CoordinateDao
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.repository.mapper.toDomain
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Database latency as the coordinate table grows.
 *
 * Skipped unless `BENCH_DB_OUT` is set, so ordinary runs and CI are unaffected. Uses an in-memory
 * Room database created by this test — it never touches the device database or any user data.
 *
 * Robolectric SQLite on the JVM is not Android's SQLite on the tablet; absolute times will differ.
 * What transfers is the **shape** of each curve with record count, which is what reveals a missing
 * index or an accidental full scan.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseScaleBenchmark {

    private fun entity(i: Int) = CoordinateEntity(
        id = "bench-$i",
        name = "Benchmark point $i",
        latitude = 40.0 + (i % 10_000) * 1e-4,
        longitude = -77.0 + (i % 7_919) * 1e-4,
        altitude = 300.0 + (i % 400),
        timestamp = 1_700_000_000_000L + i * 1_000L,
        icon = if (i % 50 == 0) "model:m1" else "ic_pin",
        color = 0,
        provider = if (i % 3 == 0) Provider.EXTERNAL_TCP else Provider.INTERNAL,
        rtkStatus = if (i % 4 == 0) RtkStatus.FIX else RtkStatus.FLOAT,
        hdop = 0.7 + (i % 10) * 0.1,
        horizontalAccuracyM = 0.02 + (i % 5) * 0.01,
        modelId = if (i % 101 == 0) "m1" else null,
    )

    private inline fun ms(body: () -> Unit): Double {
        val t = System.nanoTime(); body(); return (System.nanoTime() - t) / 1e6
    }

    @Test
    fun latencyAgainstRecordCount() = runBlocking {
        val outPath = System.getenv("BENCH_DB_OUT")
        assumeTrue("set BENCH_DB_OUT to run", outPath != null)
        val out = File(outPath!!); out.parentFile?.mkdirs()
        val sb = StringBuilder("records,insert_ms,insert_per_sec,get_all_ms,observe_first_ms," +
            "bbox_ms,bbox_rows,nearest_ms,count_ms,count_by_model_ms,get_by_id_ms," +
            "to_domain_ms,delete_1k_ms\n")

        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
        val dao: CoordinateDao = db.coordinateDao()

        var present = 0
        for (target in listOf(100, 1_000, 10_000, 50_000)) {
            val batch = (present until target).map(::entity)
            val insertMs = ms { runBlocking { dao.insertAll(batch) } }
            present = target

            var all: List<CoordinateEntity> = emptyList()
            val getAllMs = ms { runBlocking { all = dao.getAllCoordinatesList() } }
            val observeMs = ms { runBlocking { dao.observeAll().first() } }
            var bbox: List<CoordinateEntity> = emptyList()
            val bboxMs = ms { runBlocking { bbox = dao.getWithinBBox(40.2, -76.8, 40.6, -76.2) } }
            val nearestMs = ms { runBlocking { dao.getNearest(40.4, -76.5, 10) } }
            val countMs = ms { runBlocking { dao.count() } }
            val cbmMs = ms { runBlocking { dao.countByModelId("m1") } }
            val byIdMs = ms { runBlocking { dao.getById("bench-${target / 2}") } }
            val mapMs = ms { all.map { it.toDomain() } }

            // Delete then reinsert 1,000 so the row count is unchanged for the next tier.
            val victims = (0 until 1_000).map { "bench-$it" }
            val delMs = ms { runBlocking { dao.deleteByIds(victims) } }
            runBlocking { dao.insertAll((0 until 1_000).map(::entity)) }

            sb.append("$target,${"%.1f".format(insertMs)}," +
                "${"%.0f".format(batch.size / (insertMs / 1000.0))}," +
                "${"%.1f".format(getAllMs)},${"%.1f".format(observeMs)}," +
                "${"%.1f".format(bboxMs)},${bbox.size},${"%.1f".format(nearestMs)}," +
                "${"%.2f".format(countMs)},${"%.2f".format(cbmMs)},${"%.2f".format(byIdMs)}," +
                "${"%.1f".format(mapMs)},${"%.1f".format(delMs)}\n")
            println("  $target rows: insert=${"%.0f".format(insertMs)}ms getAll=${"%.0f".format(getAllMs)}ms " +
                "bbox=${"%.1f".format(bboxMs)}ms(${bbox.size}) nearest=${"%.1f".format(nearestMs)}ms " +
                "byId=${"%.2f".format(byIdMs)}ms toDomain=${"%.0f".format(mapMs)}ms")
        }
        db.close()
        out.writeText(sb.toString())
        println("database benchmark written to ${out.absolutePath}")
    }
}
