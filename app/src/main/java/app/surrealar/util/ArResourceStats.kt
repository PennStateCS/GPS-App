package app.surrealar.util

import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, process-lifetime counters for the AR native-resource pipeline (Filament assets,
 * ARCore sessions, depth-occlusion uploads, model loads, geometry indexes).
 *
 * Purpose: attribute the in-AR native memory growth measured on-device (see
 * `docs/ar-memory-stabilization-report.md`). A memory curve on its own cannot say *what* grows;
 * these counters distinguish a bounded, GC-reclaimed allocation pattern (uploads churn, create ==
 * destroy) from a genuine leak (create ≫ destroy, retained gauges climb with no ceiling).
 *
 * ## Two kinds of number — never conflate them
 * - **Cumulative** counters only ever increase since the last [reset]; they count *events*
 *   (an asset was created, a depth mesh was uploaded). They say how hard the pipeline worked.
 * - **Retained** gauges hold the *current* count of live things (assets in the cache, pending
 *   loads, retained index bytes). They say how much is held right now.
 *
 * A healthy pipeline has high cumulative churn and a flat, bounded retained set. A leak shows a
 * retained gauge that climbs with the cumulative counter.
 *
 * ## Contract
 * - **Holds no references to what it monitors.** Only primitive counters — never a Filament asset,
 *   ARCore session, buffer or entity. It can never itself retain or revive a monitored object.
 * - **Thread-safe.** Cumulative counters are atomic; gauges are `@Volatile` longs written by their
 *   single owning thread (renderer/main or GL) and read for reporting. A torn read of a gauge is
 *   harmless for diagnostics.
 * - **Negligible overhead.** The only per-frame call is [onFrameRendered] (one atomic add). Gauge
 *   setters are plain volatile writes. No allocation, no logging on the hot path.
 * - **Opt-in detail.** [snapshot] builds a report string only when asked (teardown, periodic
 *   export), not per frame.
 *
 * Reset at the start of each AR session so a session's figures are self-contained; a soak is one
 * session, so its counters span the whole soak. Surfaced in `ar-last-session.txt` via
 * [ArSessionDiagnostics.buildSummaryText].
 */
object ArResourceStats {

    // ── Cumulative event counters (monotonic since reset) ────────────────────────────────────────
    /** Filament `createAsset` calls that returned a non-null asset. */
    val filamentAssetsCreated = AtomicLong()
    /** Filament `destroyAsset` calls (one per created asset on relink / forget / stale / teardown). */
    val filamentAssetsDestroyed = AtomicLong()
    /** `IndirectLight` native objects rebuilt from ARCore's light estimate (each destroys the prior). */
    val iblRebuilds = AtomicLong()
    /** Depth-occluder vertex/index uploads to Filament (one per new depth mesh). */
    val occluderUploads = AtomicLong()
    /** Cumulative bytes of direct buffers handed to Filament by the depth occluder. */
    val occluderUploadBytes = AtomicLong()
    /** Depth-occlusion meshes built on the GL thread from an ARCore depth image. */
    val depthMeshesBuilt = AtomicLong()
    /** Cumulative bytes of the Java position/index arrays those meshes allocate. */
    val depthMeshBytes = AtomicLong()
    /** Real-model preload requests that began reading a file. */
    val modelPreloadsStarted = AtomicLong()
    /** Real-model preloads that produced an in-cache asset. */
    val modelPreloadsSucceeded = AtomicLong()
    /** Real-model preloads that ended without an asset (failed, aborted, superseded). */
    val modelPreloadsFailed = AtomicLong()
    /** Exact-geometry indexes built (eager small ones plus on-demand). */
    val geometryIndexesBuilt = AtomicLong()
    /** ARCore `Session` objects constructed. */
    val arSessionsCreated = AtomicLong()
    /** Async `Session.close()` calls started. */
    val arSessionCloseStarted = AtomicLong()
    /** Async `Session.close()` calls that returned (the thread leak upstream of close is N-2). */
    val arSessionCloseCompleted = AtomicLong()
    /** Filament frames submitted (`renderer.beginFrame` accepted). Normalises growth per frame. */
    val framesRendered = AtomicLong()

    // ── Retained gauges (current live count; set by the owner) ────────────────────────────────────
    /** Assets currently in the renderer's per-anchor cache (shown or hidden-but-cached). */
    @Volatile var activeFilamentAssets: Long = 0
    /** Native Filament objects the renderer's [app.surrealar.ui.openinar] tracker reports live. */
    @Volatile var liveNativeResources: Long = 0
    /** Real-model loads in flight (reading/parsing/uploading). */
    @Volatile var pendingAsyncLoads: Long = 0
    /** Bytes of retained exact-geometry picking indexes. */
    @Volatile var retainedGeometryIndexBytes: Long = 0
    /** Geospatial/terrain anchors currently held by the AR screen. */
    @Volatile var activeAnchors: Long = 0
    /** 1 while the depth occluder is in the scene, else 0. */
    @Volatile var occluderInScene: Long = 0

    private val cumulative: List<Pair<String, AtomicLong>> = listOf(
        "filamentAssetsCreated" to filamentAssetsCreated,
        "filamentAssetsDestroyed" to filamentAssetsDestroyed,
        "iblRebuilds" to iblRebuilds,
        "occluderUploads" to occluderUploads,
        "occluderUploadBytes" to occluderUploadBytes,
        "depthMeshesBuilt" to depthMeshesBuilt,
        "depthMeshBytes" to depthMeshBytes,
        "modelPreloadsStarted" to modelPreloadsStarted,
        "modelPreloadsSucceeded" to modelPreloadsSucceeded,
        "modelPreloadsFailed" to modelPreloadsFailed,
        "geometryIndexesBuilt" to geometryIndexesBuilt,
        "arSessionsCreated" to arSessionsCreated,
        "arSessionCloseStarted" to arSessionCloseStarted,
        "arSessionCloseCompleted" to arSessionCloseCompleted,
        "framesRendered" to framesRendered,
    )

    /** One atomic add; the only method called on the render hot path. */
    fun onFrameRendered() { framesRendered.incrementAndGet() }

    /** Clears every counter and gauge. Call at AR-session start so a session's figures stand alone. */
    fun reset() {
        cumulative.forEach { it.second.set(0) }
        activeFilamentAssets = 0
        liveNativeResources = 0
        pendingAsyncLoads = 0
        retainedGeometryIndexBytes = 0
        activeAnchors = 0
        occluderInScene = 0
    }

    /** Optional JVM/native/process memory, read by the caller (keeps this class Android-free). */
    data class MemSample(
        val javaUsedBytes: Long,
        val javaMaxBytes: Long,
        val nativeAllocBytes: Long,
        val processPssKb: Long? = null,
    )

    /**
     * Imbalances that would indicate a leak or an un-torn-down session. Each is a short, specific
     * string; an empty list means the lifecycle is balanced. Pure function of the counters.
     *
     * [sessionEnded] = true applies the stricter session-close check (every opened session should
     * have a confirmed close by the time the screen is torn down).
     */
    fun warnings(sessionEnded: Boolean = false): List<String> = buildList {
        val created = filamentAssetsCreated.get()
        val destroyed = filamentAssetsDestroyed.get()
        val live = activeFilamentAssets
        // created - destroyed should equal what is still cached (a few in-flight are tolerable).
        val outstanding = created - destroyed
        if (outstanding - live > ASSET_IMBALANCE_SLACK) {
            add("Filament asset imbalance: created=$created destroyed=$destroyed cached=$live " +
                "(outstanding ${outstanding - live} not accounted for by the cache)")
        }
        if (destroyed > created) {
            add("Filament asset over-release: destroyed=$destroyed > created=$created")
        }
        val opened = arSessionsCreated.get()
        val closeDone = arSessionCloseCompleted.get()
        val closeStarted = arSessionCloseStarted.get()
        if (sessionEnded && opened > 0 && closeDone < opened) {
            add("AR session close unconfirmed: created=$opened closeStarted=$closeStarted " +
                "closeCompleted=$closeDone (an async close that never returns strands its native state)")
        }
        if (pendingAsyncLoads < 0 || activeFilamentAssets < 0 || activeAnchors < 0) {
            add("Negative retained gauge (counter underflow): " +
                "pendingAsyncLoads=$pendingAsyncLoads assets=$activeFilamentAssets anchors=$activeAnchors")
        }
    }

    /**
     * Human-readable report, cumulative vs retained clearly separated, with imbalance warnings and
     * optional memory. Built on demand only — never on the render path.
     */
    fun snapshot(mem: MemSample? = null, sessionEnded: Boolean = false): String = buildString {
        appendLine("=== AR resource lifecycle (since session start) ===")
        appendLine("-- cumulative (events; create vs destroy should balance) --")
        val c = { n: AtomicLong -> n.get() }
        appendLine("filamentAssets      : created=${c(filamentAssetsCreated)} destroyed=${c(filamentAssetsDestroyed)}")
        appendLine("modelPreloads       : started=${c(modelPreloadsStarted)} ok=${c(modelPreloadsSucceeded)} failed=${c(modelPreloadsFailed)}")
        appendLine("geometryIndexes     : built=${c(geometryIndexesBuilt)}")
        appendLine("iblRebuilds         : ${c(iblRebuilds)}")
        appendLine("depthMeshes         : built=${c(depthMeshesBuilt)} bytes=${c(depthMeshBytes)}")
        appendLine("occluderUploads     : ${c(occluderUploads)} bytes=${c(occluderUploadBytes)}")
        appendLine("arSessions          : created=${c(arSessionsCreated)} closeStarted=${c(arSessionCloseStarted)} closeCompleted=${c(arSessionCloseCompleted)}")
        appendLine("framesRendered      : ${c(framesRendered)}")
        appendLine("-- retained (live right now; should be bounded) --")
        appendLine("activeFilamentAssets: $activeFilamentAssets")
        appendLine("liveNativeResources : $liveNativeResources")
        appendLine("pendingAsyncLoads   : $pendingAsyncLoads")
        appendLine("retainedIndexBytes  : $retainedGeometryIndexBytes")
        appendLine("activeAnchors       : $activeAnchors")
        appendLine("occluderInScene     : ${occluderInScene == 1L}")
        mem?.let {
            appendLine("-- memory (sampled) --")
            appendLine("javaHeap            : used=${it.javaUsedBytes / 1024}k max=${it.javaMaxBytes / 1024}k")
            appendLine("nativeAlloc         : ${it.nativeAllocBytes / 1024}k")
            it.processPssKb?.let { pss -> appendLine("processPss          : ${pss}k") }
        }
        val w = warnings(sessionEnded)
        appendLine("-- lifecycle warnings --")
        if (w.isEmpty()) appendLine("(none — create/destroy balanced, sessions closed)")
        else w.forEach { appendLine("⚠ $it") }
    }.trimEnd()

    /**
     * One greppable line for periodic in-run logging (e.g. once a minute). Compact so it is cheap to
     * build and easy to plot against the memory samples; the full breakdown is in [snapshot].
     */
    fun compactLine(): String =
        "AR_RESSTATS assetsCreated=${filamentAssetsCreated.get()} assetsDestroyed=${filamentAssetsDestroyed.get()} " +
        "activeAssets=$activeFilamentAssets liveNative=$liveNativeResources pendingLoads=$pendingAsyncLoads " +
        "indexBytes=$retainedGeometryIndexBytes anchors=$activeAnchors " +
        "ibl=${iblRebuilds.get()} occUploads=${occluderUploads.get()} occBytes=${occluderUploadBytes.get()} " +
        "depthMeshes=${depthMeshesBuilt.get()} depthBytes=${depthMeshBytes.get()} " +
        "sess=${arSessionsCreated.get()}/${arSessionCloseStarted.get()}/${arSessionCloseCompleted.get()} " +
        "frames=${framesRendered.get()} occInScene=${occluderInScene == 1L}"

    /** Slack for in-flight assets between a create and its matching destroy before a warning fires. */
    private const val ASSET_IMBALANCE_SLACK = 4L
}
