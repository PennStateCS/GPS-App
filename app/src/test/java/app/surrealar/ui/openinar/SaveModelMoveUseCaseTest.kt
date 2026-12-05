package app.surrealar.ui.openinar

import app.surrealar.domain.model.PlacementOperationId
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.usecase.FakeCoordinateRepository
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelMove
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The move save composes an AR move onto the point's authoritative **canonical** placement (DB v19: the
 * scalar mirror is gone). These tests express each point's base pose as canonical columns and verify the
 * saved pose by reading those columns back — the move translation (EUS: x = east, y = up, z = −north) and
 * the display yaw — never a scalar field.
 */
class SaveModelMoveUseCaseTest {

    /** A point whose base placement is [canonical], encoded in its eight canonical columns. */
    private fun point(canonical: CanonicalPlacement = CanonicalPlacement.IDENTITY, modelId: String? = "m1"): Coordinate {
        val k = canonical.toColumns()
        return Coordinate(
            id = "p1", name = "P1", latitude = 41.3, longitude = -76.0, altitude = 300.0,
            timestamp = 0L, icon = "", color = 0, modelId = modelId,
            altitudeMsl = 333.3, easting = 400_000.0, northing = 4_500_000.0, horizontalAccuracyM = 0.012,
            modelQuatW = k.quatW, modelQuatX = k.quatX, modelQuatY = k.quatY, modelQuatZ = k.quatZ,
            modelAdjScale = k.scale, modelAdjEusXM = k.eastUpSouthXM, modelAdjEusYM = k.eastUpSouthYM,
            modelAdjEusZM = k.eastUpSouthZM,
        )
    }

    /** The identity placement with one move folded in — a convenient base pose for a test point. */
    private fun placement(eastM: Float = 0f, northM: Float = 0f, upM: Float = 0f, yawDeg: Float = 0f) =
        CanonicalPlacement.IDENTITY.applyMove(ModelMove(eastM, northM, upM, yawDeg))

    private fun canonicalOf(c: Coordinate): CanonicalPlacement = CanonicalPlacement.fromColumns(
        c.modelQuatW, c.modelQuatX, c.modelQuatY, c.modelQuatZ,
        c.modelAdjScale, c.modelAdjEusXM, c.modelAdjEusYM, c.modelAdjEusZM,
    )!!

    // Exercise the same receipt-backed transaction used by production. Each new adjustment has a fresh
    // operation ID and an expected snapshot captured before the write. Production supplies a model-aware
    // base explicitly; here the default base (the point's own canonical columns) is used.
    private suspend fun SaveModelMoveUseCase.saveNew(repo: FakeCoordinateRepository, id: String,
        move: ModelMove, nowMs: Long = System.currentTimeMillis()): Coordinate {
        val expected = requireNotNull(repo.getById(id))
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val committed = saveJournaled(operation, expected, move, nowMs, repo.registrationGeneration())
        assertEquals(committed, receipt(operation))
        return requireNotNull(repo.getById(id)).also { assertEquals(it.updatedAt, committed.committedRevision) }
    }

    @Test fun `a move adds to the saved offset and never moves the point`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(placement(eastM = 1f))))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = 0.5f, northM = -2f, upM = 0.25f), nowMs = 9L)
        val c = repo.store.single()
        val k = canonicalOf(c)
        assertEquals(1.5, k.translation.x, 1e-6)        // east
        assertEquals(-2.0, -k.translation.z, 1e-6)      // north = −z
        assertEquals(0.25, k.translation.y, 1e-6)       // up
        assertEquals(41.3, c.latitude, 0.0); assertEquals(-76.0, c.longitude, 0.0); assertEquals(300.0, c.altitude, 0.0)
        assertEquals(9L, c.updatedAt)
        assertEquals("yaw untouched without a twist", 0.0, k.displayEulerDeg().first, 1e-9)
        assertEquals("one read-modify-write", 1, repo.updateByIdCount)
    }

    @Test fun `surveyed values are identical after a save`() = runTest {
        val before = point(placement(eastM = 0.3f, yawDeg = 10f))
        val repo = FakeCoordinateRepository(listOf(before))
        val saved = SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(1f, 2f, 3f, 45f), nowMs = 5L)
        for (c in listOf(saved, repo.store.single())) {
            // Bit-for-bit: the point's position and survey metadata are copied, never recomputed.
            assertEquals(before.latitude.toRawBits(), c.latitude.toRawBits())
            assertEquals(before.longitude.toRawBits(), c.longitude.toRawBits())
            assertEquals(before.altitude.toRawBits(), c.altitude.toRawBits())
            // Everything but the canonical placement columns and updatedAt is unchanged. The canonical
            // columns are written by the save and verified in the canonical-authority test below.
            assertEquals(before, c.copy(
                updatedAt = before.updatedAt,
                modelQuatW = before.modelQuatW, modelQuatX = before.modelQuatX,
                modelQuatY = before.modelQuatY, modelQuatZ = before.modelQuatZ,
                modelAdjScale = before.modelAdjScale, modelAdjEusXM = before.modelAdjEusXM,
                modelAdjEusYM = before.modelAdjEusYM, modelAdjEusZM = before.modelAdjEusZM))
        }
    }

    @Test fun `a reset back to the surveyed point leaves an identity-translation placement`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(placement(eastM = 1.25f))))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = -1.25f))
        val k = canonicalOf(repo.store.single())
        assertEquals(0.0, k.translation.x, 1e-6)
        assertEquals(0.0, k.translation.y, 1e-6)
        assertEquals(0.0, k.translation.z, 1e-6)
    }

    @Test fun `vertical save preserves existing horizontal offset and rotation exactly`() = runTest {
        // A base pose with a horizontal move and a yaw; a vertical-only save lifts it and nothing else.
        val base = CanonicalPlacement.IDENTITY.applyMove(ModelMove(eastM = 1.23456f, northM = -3.45678f, upM = 1f, yawDeg = 27.04321f))
        val before = point(base)
        val repo = FakeCoordinateRepository(listOf(before))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(upM = 0.125f), nowMs = 9L)
        val k = canonicalOf(repo.store.single())
        val b = canonicalOf(before)
        assertEquals(b.translation.x, k.translation.x, 1e-9)                 // east preserved
        assertEquals(b.translation.z, k.translation.z, 1e-9)                 // north preserved
        assertEquals(b.translation.y + 0.125, k.translation.y, 1e-6)         // up += 0.125
        assertEquals(b.displayEulerDeg().first, k.displayEulerDeg().first, 1e-9)  // yaw preserved
        assertEquals(9L, repo.store.single().updatedAt)
    }

    @Test fun `a twist adds to the point's stored yaw`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(placement(yawDeg = 20f))))
        SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(yawDeg = 5f))
        assertEquals(25.0, canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)
    }

    @Test fun `twists compose onto the stored yaw and wrap at the heading boundary`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(placement(yawDeg = 170f))))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(yawDeg = -30f))
        assertEquals(140.0, canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)
        save.saveNew(repo, "p1", ModelMove(yawDeg = 50f))
        assertEquals(-170.0, canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)   // 190° wrapped
    }

    @Test fun `sub tenth degree corrections survive save and read back`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point(placement(yawDeg = 27f))))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(yawDeg = 0.004f))
        // The quaternion keeps full Double precision — no decimal quantization of the composed yaw.
        assertEquals(27.0 + 0.004f.toDouble(), canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)
        save.saveNew(repo, "p1", ModelMove(yawDeg = -0.004f))
        assertEquals(27.0, canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)
    }

    @Test fun `an unusable base composes the move onto identity and nonfinite edits fail closed`() = runTest {
        // A point whose canonical columns are absent (never assigned): the base is identity, so a twist
        // becomes the full yaw, and a non-finite move is rejected without writing.
        val bare = point().copy(
            modelQuatW = null, modelQuatX = null, modelQuatY = null, modelQuatZ = null,
            modelAdjScale = null, modelAdjEusXM = null, modelAdjEusYM = null, modelAdjEusZM = null)
        val repo = FakeCoordinateRepository(listOf(bare))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(yawDeg = 12.5f))
        assertEquals(12.5, canonicalOf(repo.store.single()).displayEulerDeg().first, 1e-6)
        val stored = repo.store.single()
        for (bad in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertTrue(runCatching { save.saveNew(repo, "p1", ModelMove(yawDeg = bad)) }.isFailure)
            assertEquals(stored, repo.store.single())
        }
    }

    @Test fun `the save writes the canonical placement as the authority`() = runTest {
        val before = point(placement(eastM = 0.3f, yawDeg = 10f))
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        val move = ModelMove(eastM = 1f, northM = -0.5f, yawDeg = 20f)
        save.saveNew(repo, "p1", move, nowMs = 9L)

        // The durable canonical columns are the move composed onto the point's authoritative base.
        val c = repo.store.single()
        val expected = SaveModelMoveUseCase.baseCanonicalOf(before).applyMove(move).toColumns()
        assertEquals(expected.quatW, c.modelQuatW!!, 1e-12)
        assertEquals(expected.quatX, c.modelQuatX!!, 1e-12)
        assertEquals(expected.quatY, c.modelQuatY!!, 1e-12)
        assertEquals(expected.quatZ, c.modelQuatZ!!, 1e-12)
        assertEquals(expected.scale, c.modelAdjScale!!, 1e-12)
        assertEquals(expected.eastUpSouthXM, c.modelAdjEusXM!!, 1e-12)
        assertEquals(expected.eastUpSouthYM, c.modelAdjEusYM!!, 1e-12)
        assertEquals(expected.eastUpSouthZM, c.modelAdjEusZM!!, 1e-12)

        val k = canonicalOf(c)
        assertEquals("base yaw 10 + move 20", 30.0, k.displayEulerDeg().first, 1e-6)
        assertEquals(1.3, k.translation.x, 1e-6)        // east: 0.3 + 1.0
        assertEquals(-0.5, -k.translation.z, 1e-6)      // north: 0 + (−0.5)
    }

    @Test fun `two saves both count`() = runTest {
        val repo = FakeCoordinateRepository(listOf(point()))
        val save = SaveModelMoveUseCase(repo)
        save.saveNew(repo, "p1", ModelMove(eastM = 0.4f))
        save.saveNew(repo, "p1", ModelMove(eastM = 0.6f))
        assertEquals(1.0, canonicalOf(repo.store.single()).translation.x, 1e-6)
    }

    @Test fun `a failed save leaves the stored point unchanged`() = runTest {
        val before = point(placement(eastM = 0.7f))
        val repo = FakeCoordinateRepository(listOf(before)).apply { failUpdate = IllegalStateException("disk full") }
        val r = runCatching { SaveModelMoveUseCase(repo).saveNew(repo, "p1", ModelMove(eastM = 1f)) }
        assertTrue(r.isFailure)
        assertEquals(before, repo.store.single())
    }

    @Test fun `a missing point fails without writing`() = runTest {
        val repo = FakeCoordinateRepository()
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val save = SaveModelMoveUseCase(repo)
        assertTrue(runCatching { save.saveJournaled(operation, point().copy(id = "nope"), ModelMove(eastM = 1f), 9L, repo.registrationGeneration()) }.isFailure)
        assertNull(save.receipt(operation))
        assertTrue(repo.store.isEmpty())
    }

    @Test fun guardedSaveRejectsReplayEvenWhenClockDoesNotAdvance() = runTest {
        val before = point(placement(eastM = 1f)).copy(updatedAt = 42L)
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        val move = ModelMove(eastM = .5f)
        val operation = PlacementOperationId.create(repo.registrationGeneration())
        val receipt = save.saveJournaled(operation, before, move, 42L, repo.registrationGeneration())
        val saved = repo.store.single()
        assertEquals(43L, receipt.committedRevision)
        assertEquals(43L, saved.updatedAt)
        assertEquals(1.5, canonicalOf(saved).translation.x, 1e-6)
        assertTrue(runCatching { save.saveJournaled(PlacementOperationId.create(repo.registrationGeneration()), before, move, 42L, repo.registrationGeneration()) }.isFailure)
        assertEquals(saved, repo.store.single())
    }

    @Test fun guardedSaveRejectsConcurrentSurveyOrPlacementChanges() = runTest {
        val before = point(placement(eastM = 1f))
        for (changed in listOf(before.copy(latitude = 42.0), before.copy(modelAdjEusXM = 99.0))) {
            val repo = FakeCoordinateRepository(listOf(changed))
            assertTrue(runCatching {
                SaveModelMoveUseCase(repo).saveJournaled(PlacementOperationId.create(repo.registrationGeneration()), before, ModelMove(eastM = 1f), 9L, repo.registrationGeneration())
            }.isFailure)
            assertEquals(changed, repo.store.single())
        }
    }

    @Test fun journaledSaveReturnsOriginalReceiptAfterSubsequentEdit() = runTest {
        val before = point(placement(eastM = 1f)).copy(updatedAt = 42L)
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        val id = PlacementOperationId.create(repo.registrationGeneration())
        val first = save.saveJournaled(id, before, ModelMove(eastM = .5f), 42L, repo.registrationGeneration())
        repo.updateById("p1") { it.copy(modelAdjEusXM = 3.0, updatedAt = 44L) }
        assertEquals(first, save.saveJournaled(id, before, ModelMove(eastM = .5f), 42L, repo.registrationGeneration()))
        assertEquals(first, save.receipt(id))
        assertEquals(3.0, repo.store.single().modelAdjEusXM!!, 0.0)
    }

    @Test fun failedJournaledSaveDoesNotPublishReceipt() = runTest {
        val before = point()
        val repo = FakeCoordinateRepository(listOf(before)).apply { failUpdate = IllegalStateException("disk full") }
        val save = SaveModelMoveUseCase(repo)
        val id = PlacementOperationId.create(repo.registrationGeneration())
        assertTrue(runCatching { save.saveJournaled(id, before, ModelMove(eastM = 1f), 9L, repo.registrationGeneration()) }.isFailure)
        assertNull(save.receipt(id))
        assertEquals(before, repo.store.single())
    }

    @Test fun generationGuardRejectsIdenticalRestoredCoordinate() = runTest {
        val before = point().copy(updatedAt = 42L)
        val repo = FakeCoordinateRepository(listOf(before))
        val save = SaveModelMoveUseCase(repo)
        val generation = save.registrationGeneration()
        repo.mergeBackup(listOf(before))
        val operation = PlacementOperationId.create(generation)
        assertTrue(runCatching {
            save.saveJournaled(operation, before, ModelMove(eastM = 1f), 42L, generation)
        }.isFailure)
        assertNull(save.receipt(operation))
        assertEquals(before, repo.store.single())
    }
}
