package app.surrealar.ui.openinar

import app.surrealar.domain.model.PlacementOperationId
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.usecase.FakeCoordinateRepository
import io.github.pennstatecs.geokit.ar.model.ModelMove
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveModelMoveUseCaseTest {

    private fun point(east: Double? = null, yaw: Double? = null) = Coordinate(
        id = "p1", name = "P1", latitude = 41.3, longitude = -76.0, altitude = 300.0,
        timestamp = 0L, icon = "", color = 0, modelId = "m1", modelMoveEastM = east, modelYawDeg = yaw,
        altitudeMsl = 333.3, easting = 400_000.0, northing = 4_500_000.0, horizontalAccuracyM = 0.012,
    )

    // Exercise the same receipt-backed transaction used by production. Each new adjustment
    // has a fresh operation ID and an expected snapshot captured before the write.
    private suspend fun SaveModelMoveUseCase.saveNew(repo: FakeCoordinateRepository, id: String,
        move: ModelMove, fallbackYawDeg: Float, nowMs: Long = System.currentTimeMillis()): Coordinate {
        val expected = requireNotNull(repo.getById(id))
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val committed = saveJournaled(operation, expected, move, fallbackYawDeg, nowMs, repo.registrationGeneration())
        assertEquals(committed, receipt(operation))
        return requireNotNull(repo.getById(id)).also { assertEquals(it.updatedAt, committed.committedRevision) }
    }

    @Test fun `a move adds to the saved offset and never moves the point`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(east = 1.0)))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = 0.5f, northM = -2f, upM = 0.25f), fallbackYawDeg = 0f, nowMs = 9L)
        val c = repo.store.single()
        assertEquals(1.5, c.modelMoveEastM!!, 1e-9)
        assertEquals(-2.0, c.modelMoveNorthM!!, 1e-9)
        assertEquals(0.25, c.modelMoveUpM!!, 1e-9)
        assertEquals(41.3, c.latitude, 0.0); assertEquals(-76.0, c.longitude, 0.0); assertEquals(300.0, c.altitude, 0.0)
        assertEquals(9L, c.updatedAt)
        assertNull("yaw untouched without a twist", c.modelYawDeg)
        assertEquals("one read-modify-write", 1, repo.updateByIdCount)
    }

    @Test fun `surveyed values are identical after a save`() = runTest {
        val before = point(east = 0.3, yaw = 10.0)
        val repo = FakeCoordinateRepository(listOf(before))
        val saved = SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(1f, 2f, 3f, 45f), fallbackYawDeg = 0f, nowMs = 5L)
        for (c in listOf(saved, repo.store.single())) {
            // Bit-for-bit: the point's position and survey metadata are copied, never recomputed.
            assertEquals(before.latitude.toRawBits(), c.latitude.toRawBits())
            assertEquals(before.longitude.toRawBits(), c.longitude.toRawBits())
            assertEquals(before.altitude.toRawBits(), c.altitude.toRawBits())
            // Everything but the model offsets / yaw and updatedAt is unchanged.
            assertEquals(before, c.copy(modelMoveEastM = before.modelMoveEastM, modelMoveNorthM = null,
                modelMoveUpM = null, modelYawDeg = before.modelYawDeg, updatedAt = before.updatedAt))
        }
    }

    @Test fun `a reset back to the surveyed point stores no offset`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(east = 1.25)))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = -1.25f), fallbackYawDeg = 0f)
        assertNull(repo.store.single().modelMoveEastM)
    }

    @Test fun `vertical save preserves existing horizontal offsets and rotations exactly`() = runTest {
        val before = point(east = 1.23456, yaw = 27.04321).copy(
            modelMoveNorthM = -3.45678, modelMoveUpM = 1.0,
            modelPitchDeg = 4.25, modelRollDeg = -2.75, modelScale = 1.25,
        )
        val repo = FakeCoordinateRepository(listOf(before))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(upM = 0.125f), fallbackYawDeg = 0f, nowMs = 9L)

        assertEquals(before.copy(modelMoveUpM = 1.125, updatedAt = 9L), repo.store.single())
    }

    @Test fun `a twist is saved relative to the yaw the model showed`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(yaw = null)))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(yawDeg = -30f), fallbackYawDeg = 170f)
        assertEquals(140.0, repo.store.single().modelYawDeg!!, 1e-9)
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(yawDeg = 50f), fallbackYawDeg = 140f)
        assertEquals(-170.0, repo.store.single().modelYawDeg!!, 1e-9)   // wrapped
    }

    @Test fun `a twist adds to the point's stored yaw, not a stale fallback`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(yaw = 20.0)))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(yawDeg = 5f), fallbackYawDeg = 999f)
        assertEquals(25.0, repo.store.single().modelYawDeg!!, 1e-9)
    }

    @Test fun `sub tenth degree corrections survive permanent save and read back`() = runTest {
        val before = point(yaw = 27.04321)
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(yawDeg = 0.004f), fallbackYawDeg = 0f)
        assertEquals(27.04721000019, repo.store.single().modelYawDeg!!, 1e-9)
        save.saveNew(repo, "p1", ModelMove(yawDeg = -0.004f), fallbackYawDeg = 0f)
        assertEquals(before.modelYawDeg!!, repo.store.single().modelYawDeg!!, 1e-12)
    }

    @Test fun `wrap preserves fractional heading without snapping to boundary`() {
        assertEquals(-179.999, SaveModelMoveUseCase.normalizeDeg(180.001), 1e-12)
        assertEquals(179.999, SaveModelMoveUseCase.normalizeDeg(-180.001), 1e-12)
        assertEquals(180.0, SaveModelMoveUseCase.normalizeDeg(-180.0), 0.0)
        assertEquals(0.0.toRawBits(), SaveModelMoveUseCase.normalizeDeg(-360.0).toRawBits())
    }

    @Test fun `invalid stored heading falls back and nonfinite edits fail closed`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(yaw = Double.NaN)))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(yawDeg = 0.125f), fallbackYawDeg = 12.5f)
        assertEquals(12.625, repo.store.single().modelYawDeg!!, 0.0)
        val before = repo.store.single()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertTrue(runCatching { save.saveNew(repo, "p1", ModelMove(yawDeg = bad), 0f) }.isFailure)
            assertEquals(before, repo.store.single())
        }
    }

    @Test fun `small heading at a kilometre retains millimetre scale displacement agreement`() {
        val base = 27.04321
        val delta = 0.004f
        val stored = SaveModelMoveUseCase.addYaw(base, 0f, delta)
        val preview = base.toFloat() + delta
        val reopened = stored.toFloat()
        // Chord between preview and read-back yaw, at a 1 km horizontal lever arm.
        val difference = 2000.0 * kotlin.math.sin(Math.toRadians(kotlin.math.abs(
            preview.toDouble() - reopened.toDouble())) / 2.0)
        assertTrue("remaining Float precision, not storage quantization: $difference m", difference < 0.001)
        val oldRounded = 27.0
        val oldDifference = 2000.0 * kotlin.math.sin(Math.toRadians(kotlin.math.abs(stored - oldRounded)) / 2.0)
        assertTrue(oldDifference > 0.8)
    }

    @Test fun `two saves both count`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point()))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(eastM = 0.4f), 0f)
        save.saveNew(repo, "p1", ModelMove(eastM = 0.6f), 0f)
        assertEquals(1.0, repo.store.single().modelMoveEastM!!, 1e-9)
    }

    @Test fun `a failed save leaves the stored point unchanged`() = runTest {
        val before = point(east = 0.7)
        val repo = FakeCoordinateRepository(listOf(before)).apply { failUpdate = IllegalStateException("disk full") }
        val r = runCatching { SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = 1f), 0f) }
        assertTrue(r.isFailure)
        assertEquals(before, repo.store.single())
    }

    @Test fun `a missing point fails without writing`() = runTest {
        val repo = FakeCoordinateRepository()
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val save = SaveModelMoveUseCase(repo)
        assertTrue(runCatching { save.saveJournaled(operation, point().copy(id = "nope"), ModelMove(eastM = 1f), 0f, 9L, repo.registrationGeneration()) }.isFailure)
        assertNull(save.receipt(operation))
        assertTrue(repo.store.isEmpty())
    }

    @Test fun `float noise is rounded to millimetres`() {
        assertEquals(0.3, SaveModelMoveUseCase.total(0.1, 0.2f)!!, 0.0)
        assertNull(SaveModelMoveUseCase.total(null, 0.0004f))
    }
    @Test fun guardedSaveRejectsReplayEvenWhenClockDoesNotAdvance() = runTest {
        val before=point(east=1.0).copy(updatedAt=42L)
        val repo=FakeCoordinateRepository(listOf(before))
        val save=SaveModelMoveUseCase(repo)
        val move=ModelMove(eastM=.5f)
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val receipt = save.saveJournaled(operation,before,move,0f,42L,repo.registrationGeneration())
        val saved = repo.store.single()
        assertEquals(43L, receipt.committedRevision)
        assertEquals(43L,saved.updatedAt)
        assertEquals(1.5,saved.modelMoveEastM!!,0.0)
        assertTrue(runCatching { save.saveJournaled(PlacementOperationId.create(repo.registrationGeneration()),before,move,0f,42L,repo.registrationGeneration()) }.isFailure)
        assertEquals(saved,repo.store.single())
    }

    @Test fun guardedSaveRejectsConcurrentSurveyOrPlacementChanges() = runTest {
        val before=point(east=1.0)
        for(changed in listOf(before.copy(latitude=42.0),before.copy(modelYawDeg=5.0))) {
            val repo=FakeCoordinateRepository(listOf(changed))
            assertTrue(runCatching {
                SaveModelMoveUseCase(repo).saveJournaled(PlacementOperationId.create(repo.registrationGeneration()),before,ModelMove(eastM=1f),0f,9L,repo.registrationGeneration())
            }.isFailure)
            assertEquals(changed,repo.store.single())
        }
    }
    @Test fun journaledSaveReturnsOriginalReceiptAfterSubsequentEdit() = runTest {
        val before=point(east=1.0).copy(updatedAt=42L)
        val repo=FakeCoordinateRepository(listOf(before))
        val save=SaveModelMoveUseCase(repo)
        val id=PlacementOperationId.create(repo.registrationGeneration())
        val first=save.saveJournaled(id,before,ModelMove(eastM=.5f),0f,42L,repo.registrationGeneration())
        repo.updateById("p1") { it.copy(modelMoveEastM=3.0,updatedAt=44L) }
        assertEquals(first,save.saveJournaled(id,before,ModelMove(eastM=.5f),0f,42L,repo.registrationGeneration()))
        assertEquals(first,save.receipt(id))
        assertEquals(3.0,repo.store.single().modelMoveEastM!!,0.0)
    }

    @Test fun failedJournaledSaveDoesNotPublishReceipt() = runTest {
        val before=point()
        val repo=FakeCoordinateRepository(listOf(before)).apply { failUpdate=IllegalStateException("disk full") }
        val save=SaveModelMoveUseCase(repo)
        val id=PlacementOperationId.create(repo.registrationGeneration())
        assertTrue(runCatching { save.saveJournaled(id,before,ModelMove(eastM=1f),0f,9L,repo.registrationGeneration()) }.isFailure)
        assertNull(save.receipt(id))
        assertEquals(before,repo.store.single())
    }
    @Test fun generationGuardRejectsIdenticalRestoredCoordinate() = runTest {
        val before = point().copy(updatedAt=42L)
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        val generation = save.registrationGeneration()
        repo.mergeBackup(listOf(before))
        val operation = PlacementOperationId.create(generation)
        assertTrue(runCatching {
            save.saveJournaled(operation,before,ModelMove(eastM=1f),0f,42L,generation)
        }.isFailure)
        assertNull(save.receipt(operation))
        assertEquals(before,repo.store.single())
    }

}
