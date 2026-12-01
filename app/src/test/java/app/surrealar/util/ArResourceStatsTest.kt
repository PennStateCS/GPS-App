package app.surrealar.util

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [ArResourceStats] is a process-wide singleton, so each test resets it first and last to stay
 * independent. Verifies the cumulative/retained split, the imbalance warnings, and that the report
 * strings carry the numbers the memory investigation reads.
 */
class ArResourceStatsTest {

    @Before fun setUp() = ArResourceStats.reset()
    @After fun tearDown() = ArResourceStats.reset()

    @Test
    fun reset_zeroesEveryCounterAndGauge() {
        ArResourceStats.filamentAssetsCreated.set(5)
        ArResourceStats.activeFilamentAssets = 3
        ArResourceStats.occluderUploadBytes.set(1_000)
        ArResourceStats.reset()
        assertEquals(0L, ArResourceStats.filamentAssetsCreated.get())
        assertEquals(0L, ArResourceStats.activeFilamentAssets)
        assertEquals(0L, ArResourceStats.occluderUploadBytes.get())
        assertEquals(0L, ArResourceStats.framesRendered.get())
    }

    @Test
    fun onFrameRendered_isTheOnlyHotPathCounter_andIncrements() {
        repeat(120) { ArResourceStats.onFrameRendered() }
        assertEquals(120L, ArResourceStats.framesRendered.get())
    }

    @Test
    fun balancedLifecycle_hasNoWarnings() {
        // 10 created, 10 destroyed, none still cached — the healthy soak/cycle shape.
        ArResourceStats.filamentAssetsCreated.set(10)
        ArResourceStats.filamentAssetsDestroyed.set(10)
        ArResourceStats.activeFilamentAssets = 0
        ArResourceStats.arSessionsCreated.set(1)
        ArResourceStats.arSessionCloseStarted.set(1)
        ArResourceStats.arSessionCloseCompleted.set(1)
        assertTrue(ArResourceStats.warnings(sessionEnded = true).isEmpty())
    }

    @Test
    fun createdButNotDestroyedOrCached_warnsAssetImbalance() {
        // 30 created, 5 destroyed, only 3 cached → 22 outstanding, well over the in-flight slack.
        ArResourceStats.filamentAssetsCreated.set(30)
        ArResourceStats.filamentAssetsDestroyed.set(5)
        ArResourceStats.activeFilamentAssets = 3
        val w = ArResourceStats.warnings()
        assertTrue("expected an asset-imbalance warning, got $w",
            w.any { it.contains("asset imbalance", ignoreCase = true) })
    }

    @Test
    fun inFlightAssets_withinSlack_doNotWarn() {
        // created - destroyed exceeds cached by only a couple (a load mid-flight): no warning.
        ArResourceStats.filamentAssetsCreated.set(12)
        ArResourceStats.filamentAssetsDestroyed.set(8)
        ArResourceStats.activeFilamentAssets = 2   // outstanding 4, cached 2 → gap 2, within slack 4
        assertTrue(ArResourceStats.warnings().isEmpty())
    }

    @Test
    fun overRelease_warns() {
        ArResourceStats.filamentAssetsCreated.set(3)
        ArResourceStats.filamentAssetsDestroyed.set(5)
        assertTrue(ArResourceStats.warnings().any { it.contains("over-release", ignoreCase = true) })
    }

    @Test
    fun unconfirmedSessionClose_warnsOnlyOnSessionEnd() {
        ArResourceStats.arSessionsCreated.set(2)
        ArResourceStats.arSessionCloseStarted.set(2)
        ArResourceStats.arSessionCloseCompleted.set(1)
        // Mid-session an in-flight close is normal — no warning.
        assertFalse(ArResourceStats.warnings(sessionEnded = false).any { it.contains("close unconfirmed") })
        // At teardown, a close that never completed strands native state — warn.
        assertTrue(ArResourceStats.warnings(sessionEnded = true).any { it.contains("close unconfirmed") })
    }

    @Test
    fun snapshot_separatesCumulativeFromRetained_andShowsMemory() {
        ArResourceStats.filamentAssetsCreated.set(7)
        ArResourceStats.activeFilamentAssets = 4
        ArResourceStats.occluderUploads.set(2_000)
        val text = ArResourceStats.snapshot(
            mem = ArResourceStats.MemSample(
                javaUsedBytes = 50L * 1024 * 1024,
                javaMaxBytes = 256L * 1024 * 1024,
                nativeAllocBytes = 200L * 1024 * 1024,
                processPssKb = 700_000,
            ),
            sessionEnded = true,
        )
        assertTrue(text.contains("cumulative"))
        assertTrue(text.contains("retained"))
        assertTrue(text.contains("created=7"))
        assertTrue(text.contains("activeFilamentAssets: 4"))
        assertTrue(text.contains("occluderUploads     : 2000"))
        assertTrue(text.contains("processPss"))
    }

    @Test
    fun compactLine_carriesTheKeyCountersOnOneLine() {
        ArResourceStats.filamentAssetsCreated.set(9)
        ArResourceStats.depthMeshesBuilt.set(1_234)
        ArResourceStats.onFrameRendered()
        val line = ArResourceStats.compactLine()
        assertTrue(line.startsWith("AR_RESSTATS"))
        assertTrue(line.contains("assetsCreated=9"))
        assertTrue(line.contains("depthMeshes=1234"))
        assertTrue(line.contains("frames=1"))
        assertFalse("compact line must be a single line", line.contains("\n"))
    }
}
