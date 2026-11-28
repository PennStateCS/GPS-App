package app.surrealar.gnss.bus

import io.github.pennstatecs.geokit.gnss.bus.adapters.SourceAdapter
import io.github.pennstatecs.geokit.gnss.bus.adapters.Startable
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import app.surrealar.gnss.source.ConnectionProfile
import app.surrealar.gnss.source.SourceSettings
import app.surrealar.gnss.source.SourceSettings.ProviderChoice
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/**
 * Unit tests for [FixSwitchboard] source/provider routing — the layer that decides which GNSS
 * source the app shows/saves. A bug here is a survey-integrity bug (wrong position source), so these
 * focus on: provider switching, structural stale-fix suppression on switch, wrong-provider gating,
 * and no-data states.
 *
 * NOTE on staleness: [FixSwitchboard] does NOT compare fix timestamps. Its stale suppression is
 * structural — on a provider switch it nulls currentFix, clears the replay cache, and bumps the
 * bind generation so the OLD provider's fix can never carry over. Timestamp-based ordering belongs
 * to upstream adapters, so these tests assert the switch-time guarantees, not clock comparisons.
 *
 * No Android framework, network, or real adapters are used — a controllable [FakeSourceAdapter]
 * stands in for internal/external sources, and coroutines run on the test scheduler.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FixSwitchboardTest {

    // ── Test doubles ─────────────────────────────────────────────────────────────────────────

    private class FakeSourceAdapter : SourceAdapter, Startable {
        private val flow = MutableSharedFlow<Fix>(
            replay = 1, extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST
        )
        override val fixes: SharedFlow<Fix> = flow
        var startCount = 0; private set
        var stopCount = 0;  private set
        override fun start() { startCount++ }
        override fun stop() { stopCount++ }
        fun emit(fix: Fix) { flow.tryEmit(fix) }
    }

    private fun settings(initial: ProviderChoice) =
        MutableStateFlow(initial).let { flow ->
            flow to SourceSettings(
                flow,
                MutableStateFlow(emptyList<ConnectionProfile>()),
                MutableStateFlow(null),
            )
        }

    private var fixSeq = 0
    private fun fix(provider: Provider, rtk: RtkStatus = RtkStatus.FIX): Fix = Fix(
        provider = provider, timeUtc = Instant.ofEpochSecond(1000L + fixSeq++),
        timestampSource = TimestampSource.UNKNOWN, latDeg = 41.0 + fixSeq * 1e-6, lonDeg = -76.0,
        altEllipsoidalM = 100.0, altMslM = null, geoidSeparationM = null,
        hDop = null, vDop = null, pDop = null, hAccM = 0.1, vAccM = 0.1,
        stdDevEastM = null, stdDevNorthM = null, stdDevUpM = null,
        rtkStatus = rtk, satsUsed = 12, satsVisible = null, diffAgeS = null,
        speedMps = null, courseDeg = null,
    )

    // ── Startup / default binding ──────────────────────────────────────────────────────────────

    @Test fun `start binds the initial provider and forwards its fixes`() = runTest(UnconfinedTestDispatcher()) {
        val (_, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))

        sb.start(); advanceUntilIdle()
        assertEquals("initial provider's adapter must be started", 1, internal.startCount)
        assertEquals(0, external.startCount)
        assertNull("no fix before the provider emits", sb.currentFix.value)

        val f = fix(Provider.INTERNAL)
        internal.emit(f); advanceUntilIdle()
        assertEquals(f, sb.currentFix.value)
        assertEquals(listOf(f), sb.fixes.replayCache)
    }

    @Test fun `unregistered provider unbinds and emits no current fix`() = runTest(UnconfinedTestDispatcher()) {
        val (_, src) = settings(ProviderChoice.EXTERNAL_TCP)
        val internal = FakeSourceAdapter()
        // Only INTERNAL registered → EXTERNAL_TCP has no adapter (not configured).
        val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.INTERNAL to internal))

        sb.start(); advanceUntilIdle()
        assertEquals(0, internal.startCount)
        assertNull(sb.currentFix.value)   // no adapter → nothing masquerades as a fix
    }

    // ── Provider switching + structural stale suppression ──────────────────────────────────────

    @Test fun `switching to external clears the internal fix until external emits`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()

        val internalFix = fix(Provider.INTERNAL)
        internal.emit(internalFix); advanceUntilIdle()
        assertEquals(internalFix, sb.currentFix.value)

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        // The instant the switch begins, the old source's fix is gone (currentFix + replay cache).
        assertNull("old provider fix must not carry over", sb.currentFix.value)
        assertTrue("replay cache must be cleared on switch", sb.fixes.replayCache.isEmpty())
        assertEquals("new adapter started", 1, external.startCount)
        assertEquals("old adapter stopped", 1, internal.stopCount)

        val externalFix = fix(Provider.EXTERNAL_TCP)
        external.emit(externalFix); advanceUntilIdle()
        assertEquals(externalFix, sb.currentFix.value)
    }

    /**
     * Regression (multi-threaded, like production's Dispatchers.Default): a fix already inside the transform when
     * the switch happens passed the collector's first generation check. It must still not be published after the
     * switch cleared the live state.
     */
    @Test fun `a fix still in the transform when the source switches is never published`() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + pool.asCoroutineDispatcher())
        try {
            val (flow, src) = settings(ProviderChoice.INTERNAL)
            val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
            val inTransform = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            val returned = java.util.concurrent.CountDownLatch(1)
            val sb = FixSwitchboard(scope, src,
                mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external),
                fixTransform = { f ->
                    if (f.provider == Provider.INTERNAL) {
                        inTransform.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS); returned.countDown()
                    }
                    f
                })
            val published = java.util.Collections.synchronizedList(mutableListOf<Fix>())
            scope.launch { sb.fixes.collect { published += it } }
            sb.start()
            assertTrue(waitFor { internal.startCount == 1 })

            internal.emit(fix(Provider.INTERNAL))
            assertTrue("transform entered", inTransform.await(5, java.util.concurrent.TimeUnit.SECONDS))
            flow.value = ProviderChoice.EXTERNAL_TCP
            assertTrue("switch completed", waitFor { external.startCount == 1 && internal.stopCount == 1 })
            release.countDown()
            assertTrue(returned.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Give a late publish, if any, the time it would need (it would happen right after the transform returns).
            waitFor(500) { sb.currentFix.value != null || published.isNotEmpty() }

            assertNull("superseded fix must not become current", sb.currentFix.value)
            assertTrue("superseded fix must not be emitted", published.none { it.provider == Provider.INTERNAL })
            assertTrue(sb.fixes.replayCache.isEmpty())
        } finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            pool.shutdownNow()
        }
    }

    private fun waitFor(timeoutMs: Long = 5_000, cond: () -> Boolean): Boolean {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < end) { if (cond()) return true; Thread.sleep(5) }
        return cond()
    }

    @Test fun `internal fixes are ignored after switching to external (wrong-provider gating)`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        val externalFix = fix(Provider.EXTERNAL_TCP)
        external.emit(externalFix); advanceUntilIdle()
        assertEquals(externalFix, sb.currentFix.value)

        // The de-selected internal source keeps producing fixes — they must NOT be routed.
        internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()
        assertEquals("internal fix must be ignored while external is selected",
            externalFix, sb.currentFix.value)
    }

    @Test fun `switching back to internal restarts it and drops the external fix`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()

        flow.value = ProviderChoice.INTERNAL; advanceUntilIdle()
        assertNull("external fix must not carry into internal session", sb.currentFix.value)
        assertEquals("internal restarted", 2, internal.startCount)
        assertEquals("external stopped", 1, external.stopCount)
    }

    @Test fun `start() twice does not restart the already-bound adapter`() = runTest(UnconfinedTestDispatcher()) {
        val (_, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.INTERNAL to internal))

        sb.start(); advanceUntilIdle()
        sb.start(); advanceUntilIdle()   // replaces the provider watcher; same provider value
        assertEquals("no duplicate start for the same bound adapter", 1, internal.startCount)
    }

    @Test fun `rapid switching settles consistently on the final provider`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()

        // Several flips before the scheduler runs — StateFlow conflates to the last value.
        flow.value = ProviderChoice.EXTERNAL_TCP
        flow.value = ProviderChoice.INTERNAL
        flow.value = ProviderChoice.EXTERNAL_TCP
        advanceUntilIdle()

        assertNull(sb.currentFix.value)
        // Final provider is EXTERNAL: external fixes route, internal fixes do not.
        external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()
        val ext = sb.currentFix.value
        assertEquals(Provider.EXTERNAL_TCP, ext?.provider)
        internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()
        assertEquals("only the final provider routes", ext, sb.currentFix.value)
    }

    // ── No-data states ──────────────────────────────────────────────────────────────────────────

    @Test fun `external selected but silent keeps currentFix null (no masquerade)`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()
        internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        // External connected but produces no fix → must read "no fix", never the old internal one.
        assertNull(sb.currentFix.value)
        assertTrue(sb.fixes.replayCache.isEmpty())
    }

    @Test fun `stop unbinds, clears the current fix, and stops the adapter`() = runTest(UnconfinedTestDispatcher()) {
        val (_, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.INTERNAL to internal))
        sb.start(); advanceUntilIdle()
        internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()
        assertTrue(sb.currentFix.value != null)

        sb.stop(); advanceUntilIdle()
        assertEquals(1, internal.stopCount)
        assertNull(sb.currentFix.value)
        assertTrue(sb.fixes.replayCache.isEmpty())
    }

    // ── Diagnostic / state reporting ──────────────────────────────────────────────────────────

    @Test fun `lastProviderSwitchAtMs is zero before any switch and set after one`() = runTest(UnconfinedTestDispatcher()) {
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()
        assertEquals("no switch recorded on the initial bind", 0L, sb.lastProviderSwitchAtMs)

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        assertTrue("a real provider change is timestamped", sb.lastProviderSwitchAtMs > 0L)
    }

    @Test fun `selected provider is reflected by which adapter is routed`() = runTest(UnconfinedTestDispatcher()) {
        // FixSwitchboard always routes to the SELECTED provider's adapter (no internal mismatch);
        // selected vs active divergence is a higher-layer concern. Verify the routing contract.
        val (flow, src) = settings(ProviderChoice.INTERNAL)
        val internal = FakeSourceAdapter(); val external = FakeSourceAdapter()
        val sb = FixSwitchboard(backgroundScope, src,
            mapOf(ProviderChoice.INTERNAL to internal, ProviderChoice.EXTERNAL_TCP to external))
        sb.start(); advanceUntilIdle()
        internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()
        assertEquals(Provider.INTERNAL, sb.currentFix.value?.provider)
        assertEquals(ProviderChoice.INTERNAL, src.activeProvider.value)

        flow.value = ProviderChoice.EXTERNAL_TCP; advanceUntilIdle()
        external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()
        assertEquals(Provider.EXTERNAL_TCP, sb.currentFix.value?.provider)
        assertEquals(ProviderChoice.EXTERNAL_TCP, src.activeProvider.value)
    }

    // ── Liveness (receive-time watchdog) ──────────────────────────────────────────────────────

    @Test fun `current fix clears when the provider stops producing fixes and recovers on the next`() =
        runTest(UnconfinedTestDispatcher()) {
            val (_, src) = settings(ProviderChoice.INTERNAL)
            val internal = FakeSourceAdapter()
            var nowMs = 1_000L
            val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.INTERNAL to internal),
                fixStaleAfterMs = 10_000L, monotonicNowMs = { nowMs })
            sb.start(); advanceUntilIdle()

            internal.emit(fix(Provider.INTERNAL)); advanceUntilIdle()
            nowMs += 5_000; testScheduler.advanceTimeBy(5_000); testScheduler.runCurrent()
            assertTrue("still live within the window", sb.currentFix.value != null)

            nowMs += 6_000; testScheduler.advanceTimeBy(6_000); testScheduler.runCurrent()
            assertNull("frozen position must not stay live", sb.currentFix.value)
            assertTrue(sb.fixStale.value)
            assertTrue("late subscribers get no frozen replay", sb.fixes.replayCache.isEmpty())

            val f = fix(Provider.INTERNAL)
            internal.emit(f); advanceUntilIdle()
            assertEquals(f, sb.currentFix.value)
            assertEquals(false, sb.fixStale.value)
        }

    // ── Fail-closed fix transform (stabilization item 2) ───────────────────────────────────────

    /** Behaves like ReceiverFeedDatum.normalise: internal fixes untouched, external fixes transformed or throwing. */
    private class FlakyTransform {
        var failing = false
        val transformed = mutableListOf<Fix>()
        fun apply(f: Fix): Fix {
            if (f.provider == Provider.INTERNAL) return f
            if (failing) throw IllegalStateException("datum normalisation failed")
            return f.copy(latDeg = f.latDeg + 1e-5).also { transformed += it }
        }
    }

    @Test fun `a fix whose transform throws is never published and withdraws the live position`() =
        runTest(UnconfinedTestDispatcher()) {
            val (_, src) = settings(ProviderChoice.EXTERNAL_TCP)
            val external = FakeSourceAdapter()
            val t = FlakyTransform()
            val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.EXTERNAL_TCP to external),
                fixTransform = t::apply)
            val seen = mutableListOf<Fix>()
            backgroundScope.launch { sb.fixes.collect { seen += it } }
            sb.start(); advanceUntilIdle()

            external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()
            val good = t.transformed.single()
            assertEquals(good, sb.currentFix.value)

            t.failing = true
            val raw = fix(Provider.EXTERNAL_TCP)
            external.emit(raw); advanceUntilIdle()
            assertNull("no stale position stays live after a failed transform", sb.currentFix.value)
            assertTrue("pages see 'no live position'", sb.fixStale.value)
            assertTrue("late subscribers get nothing replayed", sb.fixes.replayCache.isEmpty())
            assertEquals("the raw fix never reached a consumer", listOf(good), seen)
            assertTrue(seen.none { it === raw || it == raw })

            repeat(3) { external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle() }
            assertNull(sb.currentFix.value)
            assertEquals(listOf(good), seen)
        }

    @Test fun `publishing resumes when transforms succeed again`() = runTest(UnconfinedTestDispatcher()) {
        val (_, src) = settings(ProviderChoice.EXTERNAL_TCP)
        val external = FakeSourceAdapter()
        val t = FlakyTransform().apply { failing = true }
        val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.EXTERNAL_TCP to external),
            fixTransform = t::apply)
        sb.start(); advanceUntilIdle()
        external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()
        assertNull(sb.currentFix.value)
        assertTrue(sb.fixStale.value)

        t.failing = false
        external.emit(fix(Provider.EXTERNAL_TCP)); advanceUntilIdle()
        val recovered = t.transformed.single()
        assertEquals(recovered, sb.currentFix.value)
        assertEquals(false, sb.fixStale.value)
        assertEquals(listOf(recovered), sb.fixes.replayCache)
    }

    @Test fun `internal fixes are unaffected by a transform that fails for external fixes`() =
        runTest(UnconfinedTestDispatcher()) {
            val (_, src) = settings(ProviderChoice.INTERNAL)
            val internal = FakeSourceAdapter()
            val t = FlakyTransform().apply { failing = true }
            val sb = FixSwitchboard(backgroundScope, src, mapOf(ProviderChoice.INTERNAL to internal),
                fixTransform = t::apply)
            sb.start(); advanceUntilIdle()
            val f = fix(Provider.INTERNAL)
            internal.emit(f); advanceUntilIdle()
            assertEquals(f, sb.currentFix.value)
            assertEquals(false, sb.fixStale.value)
        }
}
