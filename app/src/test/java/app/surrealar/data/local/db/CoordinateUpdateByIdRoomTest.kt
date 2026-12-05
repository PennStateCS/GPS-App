package app.surrealar.data.local.db

import app.surrealar.domain.model.PlacementOperationId
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.surrealar.data.repository.impl.CoordinateRepositoryImpl
import app.surrealar.domain.model.Coordinate
import app.surrealar.ui.openinar.SaveModelMoveUseCase
import io.github.pennstatecs.geokit.ar.model.ModelMove
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Saving a Move model offset is one transaction: no lost updates, a failed write changes nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoordinateUpdateByIdRoomTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: CoordinateRepositoryImpl

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = CoordinateRepositoryImpl(db.coordinateDao())
    }

    @After
    fun tearDown() = db.close()

    private val point = Coordinate(
        id = "p", name = "P", latitude = 41.246813579, longitude = -75.881234567, altitude = 210.123,
        timestamp = 1_000L, icon = "ic_pin", color = 0, modelMoveEastM = 0.5, altitudeMsl = 243.4,
    )

    @Test
    fun saveMove_changesOnlyTheModelOffsets() = runBlocking {
        repo.insert(point)
        val before = repo.getById("p")!!   // as stored (the mapper fills createdAt/updatedAt)
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val receipt = SaveModelMoveUseCase(repo).saveJournaled(operation, before,
            ModelMove(eastM = 1f, northM = -0.25f, yawDeg = 15f), fallbackYawDeg = 0f, nowMs = 5_000L, generation = repo.registrationGeneration())
        assertEquals(receipt, repo.placementReceipt(operation))
        val c = repo.getById("p")!!
        assertEquals(1.5, c.modelMoveEastM!!, 1e-9)
        assertEquals(-0.25, c.modelMoveNorthM!!, 1e-9)
        assertEquals(15.0, c.modelYawDeg!!, 1e-9)
        assertEquals(maxOf(5_000L, before.updatedAt + 1), c.updatedAt)
        assertEquals(c.updatedAt, receipt.committedRevision)
        assertEquals(point.latitude.toRawBits(), c.latitude.toRawBits())
        assertEquals(point.longitude.toRawBits(), c.longitude.toRawBits())
        assertEquals(point.altitude.toRawBits(), c.altitude.toRawBits())
        // Canonical columns are written by the save (checked in SaveModelMoveUseCaseTest); normalise
        // them out here so this test asserts only that the surveyed values and metadata are untouched.
        assertEquals(before, c.copy(modelMoveEastM = 0.5, modelMoveNorthM = null, modelYawDeg = null, updatedAt = before.updatedAt,
            modelQuatW = null, modelQuatX = null, modelQuatY = null, modelQuatZ = null,
            modelAdjScale = null, modelAdjEusXM = null, modelAdjEusYM = null, modelAdjEusZM = null))
    }

    @Test
    fun fractionalYaw_survivesRoomRoundTrip() = runBlocking {
        repo.insert(point.copy(modelYawDeg = 179.998))
        val before = requireNotNull(repo.getById("p"))
        val receipt = SaveModelMoveUseCase(repo).saveJournaled(PlacementOperationId.create(repo.registrationGeneration()),
            before, ModelMove(yawDeg = 0.004f), fallbackYawDeg = 0f, nowMs = before.updatedAt, generation = repo.registrationGeneration())
        val reopened = repo.getById("p")!!
        assertEquals(-179.998, reopened.modelYawDeg!!, 1e-9)
        assertEquals(receipt.committedRevision, reopened.updatedAt)
        assertEquals(point.latitude.toRawBits(), reopened.latitude.toRawBits())
        assertEquals(point.longitude.toRawBits(), reopened.longitude.toRawBits())
        assertEquals(point.modelMoveEastM, reopened.modelMoveEastM)
    }

    @Test
    fun concurrentJournaledSaves_sameBaseCommitsOnlyOnce() = runBlocking {
        repo.insert(point.copy(modelMoveEastM = null))
        val save = SaveModelMoveUseCase(repo)
        val before = requireNotNull(repo.getById("p"))
        val generation = repo.registrationGeneration()
        val operations = (1..20).map { PlacementOperationId.create(repo.registrationGeneration()) }
        val results = operations.map { operation ->
            async(Dispatchers.IO) { runCatching {
                save.saveJournaled(operation, before, ModelMove(eastM = 0.1f), 0f, before.updatedAt, generation)
            } }
        }.awaitAll()
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(0.1, repo.getById("p")!!.modelMoveEastM!!, 1e-9)
        assertEquals(1, operations.map { repo.placementReceipt(it) }.count { it != null })
        val next = requireNotNull(repo.getById("p"))
        save.saveJournaled(PlacementOperationId.create(repo.registrationGeneration()), next, ModelMove(eastM = 0.1f), 0f, next.updatedAt, generation)
        assertEquals(0.2, repo.getById("p")!!.modelMoveEastM!!, 1e-9)
    }

    @Test
    fun failedWrite_leavesTheRowUnchanged() = runBlocking {
        repo.insert(point)
        val before = repo.getById("p")
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER fail_update BEFORE UPDATE ON coordinates BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val r = runCatching { SaveModelMoveUseCase(repo).saveJournaled(operation, requireNotNull(before),
            ModelMove(eastM = 1f), fallbackYawDeg = 0f, nowMs = 5_000L, generation = repo.registrationGeneration()) }
        assertNull(repo.placementReceipt(operation))
        assertTrue(r.isFailure)
        assertEquals(before, repo.getById("p"))
    }

    @Test
    fun updateById_missingRow_returnsNull() = runBlocking {
        assertNull(repo.updateById("nope") { it.copy(name = "x") })
    }
    @Test
    fun receiptMakesReplayIdempotentAcrossLaterUpdates() = runBlocking {
        repo.insert(point)
        val dao = db.coordinateDao()
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val receipt = dao.commitPlacementSave(operation,"p",dao.registrationGeneration()) {
            it.copy(modelMoveEastM = 1.5,updatedAt = it.updatedAt+1)
        }
        repo.updateById("p") { it.copy(modelMoveEastM=2.5,updatedAt=it.updatedAt+1) }
        val replay = dao.commitPlacementSave(operation,"p",dao.registrationGeneration()) { error("Must not execute replay") }
        assertEquals(receipt,replay)
        assertEquals(receipt,dao.placementSaveReceipt(operation))
        assertEquals(2.5,repo.getById("p")!!.modelMoveEastM!!,0.0)
        assertTrue(runCatching { dao.commitPlacementSave(operation,"other",dao.registrationGeneration()) { it } }.isFailure)
    }

    @Test
    fun receiptFailureRollsBackCoordinateUpdate() = runBlocking {
        repo.insert(point)
        val dao = db.coordinateDao()
        val before = dao.getById("p")
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER fail_receipt BEFORE INSERT ON placement_save_receipts BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        assertTrue(runCatching {
            dao.commitPlacementSave(operation,"p",dao.registrationGeneration()) { it.copy(modelMoveEastM=9.0,updatedAt=it.updatedAt+1) }
        }.isFailure)
        assertEquals(before,dao.getById("p"))
        assertNull(dao.placementSaveReceipt(operation))
    }
    @Test
    fun backupMergeAndReplaceInvalidateGenerationEvenForIdenticalRows() = runBlocking {
        repo.insert(point)
        val before = requireNotNull(repo.getById("p"))
        val original = repo.registrationGeneration()
        assertEquals(original, repo.registrationGeneration())
        repo.mergeBackup(listOf(before))
        val merged = repo.registrationGeneration()
        assertTrue(original != merged)
        assertTrue(runCatching {
            repo.commitPlacementInGeneration(PlacementOperationId.create(original),"p",original) {
                it.copy(updatedAt = it.updatedAt + 1)
            }
        }.isFailure)
        assertEquals(before, repo.getById("p"))
        repo.replaceAll(listOf(before))
        assertTrue(merged != repo.registrationGeneration())
        assertEquals(before, repo.getById("p"))
    }

    @Test
    fun failedBackupMergeKeepsGenerationAndRows() = runBlocking {
        repo.insert(point)
        val before = requireNotNull(repo.getById("p"))
        val generation = repo.registrationGeneration()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TEMP TRIGGER fail_import BEFORE INSERT ON coordinates BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        assertTrue(runCatching { repo.mergeBackup(listOf(before.copy(name = "changed"))) }.isFailure)
        assertEquals(generation, repo.registrationGeneration())
        assertEquals(before, repo.getById("p"))
    }

    @Test fun retirementKeepsCurrentLegacyAndProtectedReceipts() = runBlocking {
        repo.insert(point)
        val dao = db.coordinateDao()
        val old = dao.registrationGeneration()
        val retired = PlacementOperationId.create(old)
        val protected = PlacementOperationId.create(old)
        val legacy = java.util.UUID.randomUUID().toString()
        for (op in listOf(retired,protected)) dao.commitPlacementSave(op,"p",old) {
            it.copy(updatedAt=it.updatedAt+1)
        }
        dao.insertPlacementSaveReceipt(app.surrealar.data.local.entity.PlacementSaveReceipt(legacy,"p",1L))
        dao.mergeBackup(listOf(requireNotNull(dao.getById("p"))))
        val current = dao.registrationGeneration()
        val currentOp = PlacementOperationId.create(repo.registrationGeneration())
        dao.commitPlacementSave(currentOp,"p",current) { it.copy(updatedAt=it.updatedAt+1) }
        assertEquals(1,dao.retireHistoricalReceipts(current,setOf(protected)))
        assertNull(dao.placementSaveReceipt(retired))
        assertTrue(dao.placementSaveReceipt(protected)!=null)
        assertTrue(dao.placementSaveReceipt(legacy)!=null)
        assertTrue(dao.placementSaveReceipt(currentOp)!=null)
        assertTrue(runCatching { dao.commitPlacementSave(retired,"p",old) { error("Must not replay") } }.isFailure)
        assertTrue(runCatching { dao.commitPlacementSave(retired,"p",current) { error("Must not rebind") } }.isFailure)
        assertTrue(runCatching { dao.retireHistoricalReceipts(old,emptySet()) }.isFailure)
    }

    @Test fun orphanMaintenanceDoesNotRunForRestoredAnchor() = runBlocking {
        val dao=db.coordinateDao()
        var invoked=false
        assertTrue(dao.whileAnchorAbsent("p") { invoked=true;true })
        assertTrue(invoked)
        repo.mergeBackup(listOf(point))
        invoked=false
        assertTrue(runCatching { dao.whileAnchorAbsent("p") { invoked=true;true } }.isFailure)
        assertTrue(!invoked)
    }

    @Test fun orphanMaintenanceSerializesConcurrentBackupImport() = runBlocking {
        val dao=db.coordinateDao()
        val entered=java.util.concurrent.CountDownLatch(1)
        val release=java.util.concurrent.CountDownLatch(1)
        val maintenance=async(Dispatchers.IO) {
            dao.whileAnchorAbsent("p") {
                entered.countDown()
                check(release.await(5,java.util.concurrent.TimeUnit.SECONDS))
                true
            }
        }
        try {
            assertTrue(kotlinx.coroutines.withContext(Dispatchers.IO) {
                entered.await(5,java.util.concurrent.TimeUnit.SECONDS)
            })
            val importing=async(Dispatchers.IO) { repo.mergeBackup(listOf(point)) }
            try {
                kotlinx.coroutines.delay(100)
                assertTrue(!importing.isCompleted)
            } finally { release.countDown() }
            assertTrue(maintenance.await())
            importing.await()
            assertTrue(repo.getById("p")!=null)
        } finally { release.countDown() }
    }

}
