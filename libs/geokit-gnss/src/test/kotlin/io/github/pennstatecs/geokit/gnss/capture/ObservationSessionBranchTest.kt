package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Capture-session paths not covered elsewhere: precision-target stop, timeout without samples, the
 * 1 s tick, freshness baseline rebuild after a clock step, non-finite geoid separations, stream errors,
 * cancel and repeated start. Driven deterministically by the coroutines-test scheduler.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObservationSessionBranchTest {

    private val base = Instant.parse("2026-11-21T15:00:00Z")

    private fun fix(lat: Double = 41.0, time: Instant = Instant.now(), geoid: Double? = null) = Fix(
        provider = Provider.EXTERNAL_TCP, timeUtc = time, timestampSource = TimestampSource.DEVICE,
        latDeg = lat, lonDeg = -76.0, altEllipsoidalM = 10.0, altMslM = null, geoidSeparationM = geoid,
        hDop = 1.0, vDop = 1.0, pDop = 1.0, hAccM = 0.02, vAccM = 0.03,
        stdDevEastM = null, stdDevNorthM = null, stdDevUpM = null,
        rtkStatus = RtkStatus.FIX, satsUsed = 20, satsVisible = 25, diffAgeS = 1.0, speedMps = 0.0, courseDeg = 0.0,
    )

    private fun policy(minDur: Int = 0, maxDur: Int = 100, minSamples: Int = 2, target: Double? = null) = AveragingPolicy(
        minDurationSec = minDur, maxDurationSec = maxDur, minSamples = minSamples,
        requiredMinStatus = RtkStatus.FIX, maxFixAgeSec = 30, maxDiffAgeSec = 30, horizontalPrecisionTargetM = target,
    )

    private fun TestScope.session(fixes: kotlinx.coroutines.flow.Flow<Fix>, p: AveragingPolicy) = ObservationSession(
        backgroundScope, fixes, p,
        wallNow = { base.plusMillis(testScheduler.currentTime) },
        monotonicNowMs = { testScheduler.currentTime },
    )

    @Test
    fun `precision target completes only once the horizontal spread is small enough`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 16)
        val s = session(fixes, policy(target = 0.5))
        s.start(); runCurrent()
        fixes.emit(fix(lat = 41.0)); fixes.emit(fix(lat = 41.0001))   // about 11 m apart
        runCurrent()
        val c = s.state.value as ObservationSession.State.Capturing
        assertTrue("spread ${c.spreadHorizontalM}", c.spreadHorizontalM!! > 0.5)
        // Many identical samples pull the spread below the target.
        repeat(400) { fixes.emit(fix(lat = 41.00005)) }
        runCurrent()
        val done = s.state.value
        assertTrue("was $done", done is ObservationSession.State.Complete)
        done as ObservationSession.State.Complete
        assertTrue(done.requirementsMet)
        assertTrue(done.result.spreadHorizontalM!! <= 0.5)
    }

    @Test
    fun `timeout without any accepted fix pauses with the documented reason`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 16)
        val s = session(fixes, policy(minDur = 0, maxDur = 2, minSamples = 1))
        s.start(); runCurrent()
        advanceTimeBy(2_500); runCurrent()
        assertEquals(ObservationSession.State.Paused(ObservationSession.TIMEOUT_NO_ACCEPTED_FIXES), s.state.value)
    }

    @Test
    fun `the 1 s tick advances the elapsed time while capturing`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 16)
        val s = session(fixes, policy(minDur = 60, maxDur = 120, minSamples = 1))
        s.start(); runCurrent()
        fixes.emit(fix()); runCurrent()
        assertEquals(0, (s.state.value as ObservationSession.State.Capturing).elapsedSec)
        advanceTimeBy(3_100); runCurrent()
        assertEquals(3, (s.state.value as ObservationSession.State.Capturing).elapsedSec)
    }

    @Test
    fun `a run of stale fixes rebuilds the freshness baseline`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 32)
        val s = session(fixes, policy(minSamples = 3))
        s.start(); runCurrent()
        val now = Instant.now()
        fixes.emit(fix(time = now)); runCurrent()
        // GNSS time 120 s behind the newest fix: stale (more than maxFixAgeSec = 30 s backwards).
        repeat(ObservationSession.STALE_RESET_COUNT) { fixes.emit(fix(time = now.minusSeconds(120))) }
        runCurrent()
        assertEquals(1, (s.state.value as ObservationSession.State.Capturing).samples)
        // The baseline was rebuilt: the same old time is now accepted.
        fixes.emit(fix(time = now.minusSeconds(120))); runCurrent()
        assertEquals(2, (s.state.value as ObservationSession.State.Capturing).samples)
    }

    @Test
    fun `non-finite geoid separation is not averaged`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 16)
        val s = session(fixes, policy(minSamples = 2))
        s.start(); runCurrent()
        fixes.emit(fix(geoid = Double.NaN)); fixes.emit(fix(geoid = Double.POSITIVE_INFINITY)); runCurrent()
        val done = s.state.value as ObservationSession.State.Complete
        assertNull(done.result.geoidSeparationM)
        assertNull(done.result.altMslM)
    }

    @Test
    fun `a failing fix stream pauses the session with the error`() = runTest {
        val failing = flow<Fix> { throw IllegalStateException("receiver gone") }
        val s = session(failing, policy())
        s.start(); runCurrent()
        assertEquals(ObservationSession.State.Paused("error: receiver gone"), s.state.value)
    }

    @Test
    fun `cancel returns to idle and a repeated start is ignored`() = runTest {
        val fixes = MutableSharedFlow<Fix>(extraBufferCapacity = 16)
        val s = session(fixes, policy(minSamples = 5))
        s.start(); s.start(); runCurrent()
        fixes.emit(fix()); runCurrent()
        assertEquals(1, (s.state.value as ObservationSession.State.Capturing).samples)
        s.cancel()
        assertSame(ObservationSession.State.Idle, s.state.value)
        fixes.emit(fix()); runCurrent()
        assertSame(ObservationSession.State.Idle, s.state.value)
        // A new session after cancel starts from zero samples.
        s.start(); runCurrent()
        fixes.emit(fix()); runCurrent()
        assertEquals(1, (s.state.value as ObservationSession.State.Capturing).samples)
    }
}
