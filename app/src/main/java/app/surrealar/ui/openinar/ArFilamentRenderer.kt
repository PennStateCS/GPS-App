package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import app.surrealar.util.diagnostics.LogPrivacy
import app.surrealar.util.diagnostics.DiagEvents
import app.surrealar.util.diagnostics.DiagIds
import app.surrealar.util.diagnostics.DiagLine
import app.surrealar.util.diagnostics.DiagTags
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.TextureView
import app.surrealar.util.ArSessionDiagnostics
import app.surrealar.util.DevLog
import app.surrealar.util.DiagnosticsLogger
import com.google.android.filament.*
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.FilamentAsset
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.android.UiHelper
import com.google.android.filament.utils.Utils
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelCorrectionMatrix
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ModelTransform
import app.surrealar.ui.openinar.placement.ResolvedPlacement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.Collections

/**
 * Renders GLB models at ARCore geospatial anchor positions using Filament.
 *
 * Attaches to a [TextureView] with `isOpaque` = false that sits on top of the
 * existing camera-background [android.opengl.GLSurfaceView] in the layout.
 * Filament clears to transparent (RGBA 0,0,0,0) each frame so the camera feed
 * shows through wherever no model is rendered.
 *
 * ## Surface lifecycle
 * [UiHelper] is used instead of a manual [TextureView.SurfaceTextureListener] so that
 * the underlying EGL surface is created with `EGL_TIMESTAMPS_ANDROID = EGL_TRUE`.
 * Without this attribute, Filament's `FrameInfoManager` — which calls
 * `eglGetFrameTimestampsANDROID` after every `endFrame()` — returns
 * `EGL_BAD_ACCESS` spam in logcat. [UiHelper] sets the attribute automatically.
 *
 * ## Threading contract
 * All public methods ([init], [preload], [tickAndApplyLoads], [renderFrame], [destroy])
 * **must be called from the main thread** (the Choreographer callback or Fragment lifecycle).
 * File I/O inside [preload] is dispatched to [Dispatchers.IO] automatically.
 *
 * ## Typical lifecycle
 * ```
 * onViewCreated  → init(textureView)
 * setCoordinates → preload(key, filePath, lifecycleScope)
 * Choreographer  → tickAndApplyLoads(modelPoses)   // every frame — pumps uploads
 * Choreographer  → renderFrame(frameTimeNs, view, proj)  // only when poses non-empty
 * onDestroyView  → destroy()
 * ```
 */
class ArFilamentRenderer {

    // -------------------------------------------------------------------------
    // Public data types

    /** The pose of one model-linked anchor that should be rendered this frame. */
    data class ModelPose(
        /** Unique key — coordinate ID — so the asset cache is keyed per anchor. */
        val key: String,
        /**
         * 4×4 column-major world matrix from [com.google.ar.core.Anchor.pose] toMatrix().
         * Must be the **raw** anchor pose — do NOT pre-scale the basis columns via Matrix.scaleM.
         * Scaling is handled inside [tickAndApplyLoads] via [coordScale] so the correction
         * matrix and bounding-box normalization thresholds use the correct effective scale.
         */
        val worldMatrix: FloatArray,
        /** Absolute path to the .glb file. */
        val filePath: String,
        /**
         * Global scale factor applied to this model in addition to [ModelPlacement.scale].
         * Corresponds to the per-session "model scale" slider (default 1.0 = real-world size).
         * Folded into `effScale` inside [tickAndApplyLoads] so the correction matrix,
         * normalization threshold, and placement all account for the full intended scale.
         */
        val coordScale: Float = 1.0f,
        /** True only for a tracked geographic anchor created at its stored ellipsoidal height. */
        val storedHeightAnchor: Boolean = false
    )

    // -------------------------------------------------------------------------
    // Private state

    private data class CachedAsset(
        val asset: FilamentAsset,
        /**
         * True once `scene.addEntities` has been called for this asset.
         */
        var addedToScene: Boolean = false,
        /**
         * Number of [tickAndApplyLoads] calls since [ResourceLoader.asyncBeginLoad] was called
         * for this asset.  Used as a per-asset readiness gate: once this reaches
         * [MIN_TICKS_BEFORE_SCENE_ADD] the asset is added to the scene regardless of the
         * global [ResourceLoader.asyncGetLoadProgress] value.
         *
         * Background: asyncGetLoadProgress() aggregates decode-task completions across ALL
         * loaded assets.  When many assets are loaded simultaneously (e.g. a 25-point test
         * grid), Filament's decode thread pool can be overwhelmed and drops tasks silently,
         * causing global progress to stall permanently below 1.0.  The per-asset tick counter
         * bypasses this: mesh buffers are uploaded synchronously inside asyncBeginLoad(), so
         * after a few vsync ticks the GPU data is resident and safe to render.
         */
        var ticksSinceLoad: Int = 0,
        /**
         * Combined centering + normalization matrix applied to the world transform each frame
         * for imported models whose geometry is far from origin or whose units are non-metric.
         * Null = no correction needed (model is well-formed or is a test-grid asset).
         * Computed once when the asset is first added to the scene.
         */
        var correctionMatrix: FloatArray? = null,
        /**
         * Per-coordinate scalar placement — the non-authoritative gesture/change-detection/relink key.
         * Replaced by [updatePlacement]. The rendered matrix comes from [resolved], not this.
         */
        var placement: ModelPlacement = ModelPlacement(),
        /**
         * The authoritative render-path placement (canonical quaternion + anchoring metadata) folded into
         * [correctionMatrix] via [ResolvedPlacement.correctionMatrix]. Replaced by [updatePlacement]; the
         * matrix is recomputed on the next scene add. A non-renderable value keeps the model out of the scene.
         */
        var resolved: ResolvedPlacement = ResolvedPlacement.IDENTITY,
        /** The GLB this asset was loaded from. A different file for the same key (relink) reloads. */
        val filePath: String = "",
        /**
         * True once the asset has been in the scene at least once. A hidden asset
         * (addedToScene=false) that was previously shown has already finished its upload and
         * must not be re-submitted to [ResourceLoader.asyncBeginLoad].
         */
        var everAddedToScene: Boolean = false,
        var pickIndex: MeshSnapping? = null,
        var geometryAvailability: ModelGeometryAvailability = ModelGeometryAvailability.NOT_READY,
        /** Last effective on-demand cap, kept with a refusal so the UI can explain it accurately. */
        var geometryLimitNote: String? = null,
        val indexedSha256: String? = null,
        var indexBytes: Long = 0,
        var indexLastUsed: Long = 0,
        var pickMatrix: FloatArray? = null,
        var poseTick: Long = -1L,
        var renderedScale: Float? = null,
        var renderedStoredAnchor: Boolean = false
    )

    private lateinit var engine: Engine
    private lateinit var renderer: Renderer
    private lateinit var scene: Scene
    /**
     * Scene with no entities, swapped into [view] by [renderFrame] when `hideModels` is set (camera
     * tracking lost) so a transparent frame is drawn without removing/destroying any cached asset.
     */
    private lateinit var emptyScene: Scene
    private lateinit var view: View
    private lateinit var camera: Camera
    private var cameraEntity: Int = 0
    private var sunEntity: Int = 0
    /** Ambient light so faces away from the sun never render black; rebuilt when the estimate shifts. */
    private var indirectLight: IndirectLight? = null
    private var lighting: ArLighting.State? = null
    private var lastIblSh: FloatArray? = null
    private var lastIblRebuildMs = 0L
    private var lastLightLogMs = 0L

    private var swapChain: SwapChain? = null

    /** Depth-only renderable for real-world occlusion; null if it failed to initialise. */
    private var occluder: FilamentDepthOccluder? = null

    /**
     * [UiHelper] manages EGL surface creation for the [TextureView].
     * Crucially, it creates the EGL window surface with `EGL_TIMESTAMPS_ANDROID = EGL_TRUE`
     * (on devices that support the `EGL_ANDROID_get_frame_timestamps` extension), which
     * prevents the `EGL_BAD_ACCESS` spam from Filament's `FrameInfoManager`.
     */
    private lateinit var uiHelper: UiHelper

    private lateinit var assetLoader: AssetLoader
    /**
     * The glTF material provider. [AssetLoader] takes it as a constructor argument but does **not**
     * own it: `AssetLoader.destroy()` calls only `nDestroyAssetLoader`, so the provider's materials
     * and its own native object have to be released separately (see [destroy]). Held in a field for
     * exactly that reason — constructing it inline leaks it once per renderer.
     */
    private lateinit var materialProvider: UbershaderProvider
    /** Loads real (user) models. Never cancelled while the renderer is alive. */
    private lateinit var resourceLoader: ResourceLoader
    /**
     * Loads debug test-grid pins only. Clearing the grid mid-load needs asyncCancelLoad(), which cancels
     * EVERY pending texture decode on its loader; with one shared loader that killed a real model's
     * textures and the model rendered black (gltfio won't restart an asset it already began). Keeping
     * the pins on their own loader confines the cancel to them.
     */
    private lateinit var testResourceLoader: ResourceLoader

    private fun loaderFor(key: String): ResourceLoader =
        if (key.startsWith(TEST_GRID_KEY_PREFIX)) testResourceLoader else resourceLoader

    /** World-space box (minX, minY, minZ, maxX, maxY, maxZ) of each real model in the scene, this frame (main thread). */
    private val worldBounds = HashMap<String, FloatArray>()

    /**
     * Where model [key] is in the world this frame, as an axis-aligned box (minX, minY, minZ, maxX,
     * maxY, maxZ), or null when it isn't in the scene. Lets a tap anywhere on a model select it.
     */
    fun worldBounds(key: String): FloatArray? = worldBounds[key]?.takeIf { anchorAssets[key]?.poseTick == tickCount }

    internal fun hasRetainedPose(key: String): Boolean =
        anchorAssets[key]?.addedToScene == true && key in worldBounds

    internal fun hasCurrentPose(key: String): Boolean =
        anchorAssets[key]?.let { it.addedToScene && it.poseTick == tickCount } == true

    internal fun geometryAvailability(key: String): ModelGeometryAvailability {
        val cached = anchorAssets[key] ?: return ModelGeometryAvailability.NOT_READY
        if (cached.geometryAvailability != ModelGeometryAvailability.READY) return cached.geometryAvailability
        if (!hasCurrentPose(key) || key !in worldBounds || cached.pickMatrix == null)
            return ModelGeometryAvailability.NOT_READY
        return ModelGeometryAvailability.READY
    }

    /** Reason plus the actual device/free-budget cap from the most recent indexing attempt. */
    internal fun geometryAvailabilityMessage(key: String): String {
        val cached = anchorAssets[key]
        val availability = geometryAvailability(key)
        if (availability == ModelGeometryAvailability.NOT_READY) {
            return when {
                cached == null && key in loadingKeys -> "Model is still loading. Wait until loading completes before selecting a correspondence."
                cached == null -> "Model is not loaded in the current renderer. Reopen AR and try again."
                else -> "The model pose for the latest submitted frame is not ready. Wait for tracking and another rendered frame."
            }
        }
        val note = cached?.geometryLimitNote
        return if (note != null && availability != ModelGeometryAvailability.READY) {
            "${availability.explanation}. $note"
        } else availability.explanation
    }

    /** Main thread: a selected model is protected from eager-index eviction. */
    internal fun protectGeometry(key: String?) {
        protectedGeometryKey = key
        key?.let { anchorAssets[it]?.indexLastUsed = ++indexClock }
    }

    private fun admitGeometry(key: String, bytes: Long, allowEviction: Boolean): Boolean {
        val entries = anchorAssets.mapNotNull { (id, asset) ->
            if (id == key || asset.pickIndex == null) null else
                GeometryIndexBudget.Entry(id, asset.indexBytes, asset.indexLastUsed,
                    !allowEviction || id == protectedGeometryKey)
        }
        val plan = GeometryIndexBudget.evictionPlan((geometryBudget - geometryReservation).coerceAtLeast(0L), bytes, entries) ?: return false
        for (id in plan) {
            anchorAssets[id]?.apply {
                pickIndex = null
                indexBytes = 0
                geometryAvailability = ModelGeometryAvailability.INDEX_CAPACITY
            }
        }
        return true
    }

    /** Build exact geometry on demand, verifying bytes against the rendered asset before publishing. */
    internal fun requestGeometry(key: String, scope: CoroutineScope) {
        val cached = anchorAssets[key] ?: return
        if (!initialized || cached.geometryAvailability !in setOf(ModelGeometryAvailability.INDEX_CAPACITY, ModelGeometryAvailability.MEMORY_LIMIT)) return
        val expectedHash = cached.indexedSha256 ?: return
        val path = cached.filePath ?: return
        cached.geometryLimitNote = null
        cached.geometryAvailability = ModelGeometryAvailability.INDEX_BUILDING
        scope.launch(Dispatchers.Main) {
            try {
                geometryBuildSemaphore.withPermit {
                    if (!initialized || anchorAssets[key] !== cached) return@withPermit
                    // Do not evict useful indexes for a hypothetical worst case. Bound the build
                    // by the currently free retained budget, including BVH construction scratch.
                    val occupied = anchorAssets.values.sumOf { it.indexBytes }
                    val available = (geometryBudget - occupied - geometryReservation).coerceAtLeast(0L)
                    val limits = GeometryIndexBudget.buildLimits(available)
                    val reservation = GeometryIndexBudget.buildEstimate(limits.first, limits.second)
                    if (limits.first == 0 || limits.second == 0 ||
                        !admitGeometry(key, reservation, allowEviction = false)) {
                        cached.geometryLimitNote = "No additional geometry index can be built within the currently free retained-index budget. Existing indexes are retained until the renderer releases them."
                        cached.geometryAvailability = ModelGeometryAvailability.MEMORY_LIMIT
                        return@withPermit
                    }
                    val effectiveLimitNote = "Current free budget permits at most ${limits.first} vertices and ${limits.second} triangles for an on-demand index. This is a conservative retained-JVM estimate, not a process-wide memory guarantee."
                    geometryReservation = reservation
                    val (geometry, state) = try { withContext(Dispatchers.Default) {
                        try {
                            val bytes = withContext(Dispatchers.IO) {
                                java.io.FileInputStream(path).use { input ->
                                    val out = java.io.ByteArrayOutputStream()
                                    val buffer = ByteArray(64 * 1024)
                                    var remaining = ModelGeometryAvailability.MAX_FILE_BYTES + 1
                                    while (remaining > 0) {
                                        val n = input.read(buffer, 0, minOf(buffer.size, remaining))
                                        if (n < 0) break
                                        out.write(buffer, 0, n)
                                        remaining -= n
                                    }
                                    out.toByteArray()
                                }
                            }
                            if (bytes.size > ModelGeometryAvailability.MAX_FILE_BYTES)
                                null to ModelGeometryAvailability.FILE_LIMIT
                            else if (geometryHash(bytes) != expectedHash)
                                null to ModelGeometryAvailability.MODEL_CHANGED
                            else buildGeometry(bytes, limits.first, limits.second)
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: OutOfMemoryError) { null to ModelGeometryAvailability.INDEX_CAPACITY }
                        catch (e: Exception) { null to ModelGeometryAvailability.UNSUPPORTED_GEOMETRY }
                    }
                    } finally { geometryReservation = 0L }
                    if (!initialized || anchorAssets[key] !== cached) return@withPermit
                    val cost = geometry?.let { GeometryIndexBudget.estimate(it.mesh.vertexCount, it.mesh.triangleCount) } ?: 0L
                    if (geometry != null && admitGeometry(key, cost, allowEviction = true)) {
                        cached.pickIndex = geometry
                        cached.indexBytes = cost
                        cached.indexLastUsed = ++indexClock
                        cached.geometryLimitNote = null
                        cached.geometryAvailability = ModelGeometryAvailability.READY
                    } else {
                        cached.geometryLimitNote = effectiveLimitNote
                        cached.geometryAvailability = if (geometry == null) state else ModelGeometryAvailability.INDEX_CAPACITY
                    }
                }
            } finally {
                if (anchorAssets[key] === cached && cached.geometryAvailability == ModelGeometryAvailability.INDEX_BUILDING)
                    cached.geometryAvailability = ModelGeometryAvailability.INDEX_CAPACITY
            }
        }
    }

    private fun geometryHash(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun buildGeometry(bytes: ByteArray, vertices: Int, triangles: Int):
        Pair<MeshSnapping?, ModelGeometryAvailability> =
        try {
            val mesh = io.github.pennstatecs.geokit.models.gltf.GlbMeshReader.read(bytes, vertices, triangles)
            if (mesh.triangleCount == 0) null to ModelGeometryAvailability.EMPTY_GEOMETRY
            else {
                app.surrealar.util.ArResourceStats.geometryIndexesBuilt.incrementAndGet()
                MeshSnapping(mesh) to ModelGeometryAvailability.READY
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: OutOfMemoryError) { null to ModelGeometryAvailability.INDEX_CAPACITY }
        catch (e: Exception) { null to ModelGeometryAvailability.extractionFailure(e) }

    /** Null means exact picking unavailable; positive infinity means a confirmed miss. Main thread. */
    fun pickDistance(key: String, ray: io.github.pennstatecs.geokit.models.spatial.MeshRay): Double? {
        val cached = anchorAssets[key] ?: return null
        if (!hasCurrentPose(key)) return null
        val index = cached.pickIndex ?: return null
        cached.indexLastUsed = ++indexClock
        val matrix = cached.pickMatrix ?: return null
        return try {
            index.distance(matrix,ray)
        } catch (e: IllegalArgumentException) { null }
    }

    /** Exact correspondence only. No approximate fallback. Main thread, visible asset required. */
    internal fun pickCorrespondence(key:String,ray:io.github.pennstatecs.geokit.models.spatial.MeshRay,
        snap:MeshSnapping.Snap,maxSnapM:Double):MeshSnapping.Selection? {
        val cached=anchorAssets[key]?:return null
        if(!hasCurrentPose(key)||key !in worldBounds)return null
        val geometry=cached.pickIndex?:return null
        cached.indexLastUsed = ++indexClock
        val matrix=cached.pickMatrix?:return null
        return try{geometry.select(matrix,ray,snap,maxSnapM)}catch(_:IllegalArgumentException){null}
    }

    /**
     * Snapshot the same anchor-local correction used for exact picking and drawing.
     * Main thread only. The caller supplies verified geographic origins and provenance;
     * terrain/ground-snapped anchors must not be passed to this adapter.
     * The returned resolver is a snapshot, not a live placement handle.
     */
    /** Fingerprint of the exact bytes that produced the current mesh index, not a later file read. */
    internal fun indexedModelFingerprint(key:String,path:String):String? =
        anchorAssets[key]?.takeIf { it.filePath==path && it.pickIndex!=null }?.indexedSha256

    internal fun correspondenceResolution(key: String, expectedFilePath: String,
        modelRevision: String, surveyFrame: String,
        expectedPlacement: ModelPlacement, expectedScale: Float,
        anchor: io.github.pennstatecs.geokit.local.LocalEnu,
        survey: io.github.pennstatecs.geokit.local.LocalEnu): ModelCoordinateResolution? {
        val cached = anchorAssets[key] ?: return null
        if (!hasCurrentPose(key) || key !in worldBounds ||
            cached.filePath != expectedFilePath || cached.pickIndex == null ||
            cached.pickMatrix == null || cached.placement != expectedPlacement ||
            cached.renderedScale != expectedScale || !cached.renderedStoredAnchor) return null
        val correction = cached.correctionMatrix ?: return null
        return ModelCoordinateResolution(modelRevision, surveyFrame, correction, anchor, survey,
            cached.pickIndex?.mesh?.bounds())
    }

    /** The asset's bounding box corners through [world], as an axis-aligned world box. */
    private fun worldAabb(asset: FilamentAsset, world: FloatArray): FloatArray =
        io.github.pennstatecs.geokit.ar.model.TransformedBounds.worldAabb(asset.boundingBox.center, asset.boundingBox.halfExtent, world)

    /** File each in-flight real-model load was started with (main thread). */
    private val loadingPaths = HashMap<String, String>()
    /** Latest preload request that arrived while that key was loading: file, placement, resolved, scope (main thread). */
    private data class PendingPreload(
        val filePath: String,
        val placement: ModelPlacement,
        val resolved: ResolvedPlacement,
        val scope: CoroutineScope,
    )
    private val pendingPreloads = HashMap<String, PendingPreload>()
    /** Wanted file + generation per real-model key: discards loads that finish after a delete/relink (main thread). */
    private val loadTracker = ModelLoadTracker()
    // Main-thread placement authority, including edits while an asset is still loading.
    private val desiredPlacements = HashMap<String, ModelPlacement>()
    // The authoritative render-path placement, in step with desiredPlacements (main thread).
    private val desiredResolved = HashMap<String, ResolvedPlacement>()

    /**
     * Applies a new per-coordinate placement (scale / yaw / pitch / roll / origin / offsets) to an
     * already-loaded model without reloading it. The correction matrix was computed when the model was
     * added to the scene, so the model is taken out of the scene here and the normal re-add path (the
     * same one hide/unhide uses) recomputes it from the new placement on the next frame. Main thread.
     */
    fun updatePlacement(key: String, placement: ModelPlacement, resolved: ResolvedPlacement) {
        if (!initialized) return
        desiredPlacements[key] = placement
        desiredResolved[key] = resolved
        pendingPreloads[key]?.let { pendingPreloads[key] = it.copy(placement = placement, resolved = resolved) }
        val cached = anchorAssets[key] ?: return
        if (cached.placement == placement && cached.resolved == resolved) return
        cached.placement = placement
        cached.resolved = resolved
        cached.poseTick = -1L
        cached.pickMatrix = null
        worldBounds.remove(key)
        if (cached.addedToScene) {
            runCatching { scene.removeEntities(cached.asset.entities) }
            cached.addedToScene = false
        }
        DevLog.d(TAG) { "Model placement updated key=$key" }   // per frame while dragging: logcat only
    }

    /**
     * Drops the cached model for [key] (a coordinate that was deleted, unlinked, or relinked to another
     * file) and frees its Filament asset. An asset still uploading can't be destroyed mid-load
     * (PreconditionPanic), so the real-model loader's pending loads are cancelled first and restarted for
     * the other assets that haven't finished — the same pattern used for test-grid assets. Main thread.
     */
    fun forgetModel(key: String) {
        if (isTestKey(key)) return
        pendingPreloads.remove(key)
        desiredPlacements.remove(key)
        desiredResolved.remove(key)
        loadTracker.forget(key)   // a load still in flight for it is discarded when it finishes
        val cached = anchorAssets.remove(key) ?: return
        worldBounds.remove(key)
        val stillLoading = !cached.everAddedToScene
        if (stillLoading) resourceLoader.asyncCancelLoad()
        if (cached.addedToScene) runCatching { scene.removeEntities(cached.asset.entities) }
        runCatching { assetLoader.destroyAsset(cached.asset) }
            .onSuccess { app.surrealar.util.ArResourceStats.filamentAssetsDestroyed.incrementAndGet() }
            .onFailure { DiagnosticsLogger.w(DIAG, "Model asset destroy failed key=$key", it) }
        loadStartMs.remove(key)
        if (stillLoading) {
            for ((k, c) in anchorAssets) {
                if (!isTestKey(k) && !c.everAddedToScene) {
                    runCatching { resourceLoader.asyncBeginLoad(c.asset) }
                        .onFailure { DiagnosticsLogger.w(DIAG, "Model asset load restart failed key=$k", it) }
                }
            }
        }
        DiagnosticsLogger.i(DIAG, "Model removed from AR cache key=$key")
    }

    /** Forgets every cached real model whose key is not in [keys] (deleted or unlinked coordinates). */
    fun retainModels(keys: Set<String>) {
        anchorAssets.keys.filter { !isTestKey(it) && it !in keys }.forEach(::forgetModel)
        pendingPreloads.keys.retainAll(keys)
        desiredPlacements.keys.removeAll { !isTestKey(it) && it !in keys }
        desiredResolved.keys.removeAll { !isTestKey(it) && it !in keys }
        loadTracker.retain(keys)   // also covers keys whose first load is still in flight (not cached yet)
    }

    /** One [CachedAsset] per anchor key (coordinate ID). */
    private val anchorAssets = mutableMapOf<String, CachedAsset>()
    /** Keys currently being loaded so duplicate preload requests are ignored. */
    private val loadingKeys = Collections.synchronizedSet(mutableSetOf<String>())
    // Raw bytes belong to each bounded preload. No shared path-keyed cache: a replacement
    // at the same path must not reuse another load's bytes, and teardown must not race IO.
    /** Limit concurrent preload work to reduce pressure during large test grids. */
    private val preloadSemaphore = Semaphore(permits = 2)
    private val geometryBuildSemaphore = Semaphore(permits = 1)
    private val geometryBudget = GeometryIndexBudget.capacity(Runtime.getRuntime().maxMemory())
    private var protectedGeometryKey: String? = null
    private var indexClock = 0L
    private var geometryReservation = 0L

    private var initialized = false

    /** Native objects [init] creates, each marked as soon as it exists (see [destroy]). */
    internal enum class FilamentResource {
        ENGINE, RENDERER, SCENE, EMPTY_SCENE, CAMERA_ENTITY, CAMERA, VIEW,
        ASSET_LOADER, MATERIAL_PROVIDER, RESOURCE_LOADER, TEST_RESOURCE_LOADER, UI_HELPER,
    }
    private val resources = NativeResourceTracker<FilamentResource>()

    /**
     * Called on the main thread when a model whose geometry is far from its local origin
     * is first added to the scene with a placement preset (ORIGIN or CUSTOM) that is unlikely
     * to show the geometry correctly. The fragment uses this to show a one-time snackbar
     * guiding the user to switch to Bottom Center or Custom Offset.
     *
     * `coordId` — the coordinate ID; `modelFileName` — the model's file basename;
     * `originToBottomCenterM` — distance from local origin to visible geometry bottom center.
     */
    var onModelPlacementWarning: ((coordId: String, modelFileName: String, originToBottomCenterM: Float) -> Unit)? = null

    /** Counts every tickAndApplyLoads() call; used to throttle per-frame log spam. */
    private var tickCount = 0L
    /** Whether isReadyToRender was false on the last renderFrame call — avoids log spam. */
    private var lastReadyToRender = true

    // Logging-only state (no effect on loading or rendering).
    /** "renderer not initialized" is logged once, not per preload key. */
    private var loggedNotInitialized = false
    /** Test-grid preload batch, summarised in one line when it settles. Guarded by [testBatchLock]. */
    private val testBatchLock = Any()
    private var testPreloadPending = 0
    private var testPreloadOk = 0
    private var testPreloadFailed = 0
    /** Key + placement + scale combos whose MODEL_* lines were logged, so hide/unhide re-adds don't re-log. */
    private val placementLogged = HashSet<String>()
    // Keys whose canonical placement is torn/invalid (skipped, not drawn) — logged once each (§9).
    private val unrenderableLogged = HashSet<String>()
    /** Preload start time per real-model key until it first reaches the scene or fails (stuck-loading warning). */
    private val loadStartMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Keys already reported as stuck loading. */
    private val stuckLogged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // -------------------------------------------------------------------------
    // Debug / diagnostics

    enum class ModelLoadState { NOT_REQUESTED, LOADING, IN_SCENE }

    /**
     * Returns the current load state for [key]. Call from the main thread: this reads [anchorAssets],
     * which is a plain (non-concurrent) map confined to the main thread — every mutation happens in the
     * Choreographer tick, the [preload] main-continuation, and [destroy], all of which run on main.
     */
    fun modelLoadState(key: String): ModelLoadState {
        val cached = anchorAssets[key] ?: return ModelLoadState.NOT_REQUESTED
        return if (cached.addedToScene) ModelLoadState.IN_SCENE else ModelLoadState.LOADING
    }

    // -------------------------------------------------------------------------
    // Lifecycle

    /**
     * Create the Filament engine and attach [UiHelper] to [textureView].
     *
     * If any step throws, everything created so far is released (via [destroy]) before the error is
     * rethrown, so a failed init leaks no native objects; calling [destroy] afterwards is a no-op.
     */
    fun init(textureView: TextureView) {
        check(!initialized && resources.isEmpty) { "ArFilamentRenderer.init() called on a live renderer" }
        try {
            initResources(textureView)
        } catch (t: Throwable) {
            DiagnosticsLogger.e(DIAG, "AR renderer init failed: releasing partially created resources " +
                "created=${resources.liveResources}", t)
            destroy()
            throw t
        }
    }

    private fun initResources(textureView: TextureView) {
        Utils.init()   // loads Filament native .so — must precede Engine.create()
        engine   = Engine.create().also { resources.created(FilamentResource.ENGINE) }
        renderer = engine.createRenderer().also { resources.created(FilamentResource.RENDERER) }
        scene    = engine.createScene().also { resources.created(FilamentResource.SCENE) }
        emptyScene = engine.createScene().also { resources.created(FilamentResource.EMPTY_SCENE) }

        cameraEntity = EntityManager.get().create().also { resources.created(FilamentResource.CAMERA_ENTITY) }
        camera = engine.createCamera(cameraEntity).also { resources.created(FilamentResource.CAMERA) }

        view = engine.createView().also { v ->
            resources.created(FilamentResource.VIEW)
            v.scene  = scene
            v.camera = camera
        }

        // Transparent clear — the GLSurfaceView camera background shows through.
        renderer.clearOptions = Renderer.ClearOptions().apply {
            clearColor = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
            clear = true
        }
        scene.skybox = null  // no opaque background layer

        // Directional sunlight so PBR-material models are lit without a KTX environment.
        sunEntity = EntityManager.get().create()
        LightManager.Builder(LightManager.Type.DIRECTIONAL)
            .direction(0.5f, -1.0f, -0.5f)
            .intensity(100_000f)
            .castShadows(false)
            .build(engine, sunEntity)
        scene.addEntity(sunEntity)
        // Ambient light from the start (fallback); ARCore's estimate takes over in updateLighting().
        applyLighting(ArLighting.fallback(), force = true)

        // Depth occluder (optional): failure only disables occlusion, never the renderer.
        occluder = runCatching { FilamentDepthOccluder(engine, textureView.context.assets) }
            .onFailure { DiagnosticsLogger.w(DIAG, "AR depth occluder init failed: occlusion unavailable", it) }
            .getOrNull()

        // GLB loading infrastructure.
        materialProvider = UbershaderProvider(engine)
            .also { resources.created(FilamentResource.MATERIAL_PROVIDER) }
        assetLoader    = AssetLoader(engine, materialProvider, EntityManager.get())
            .also { resources.created(FilamentResource.ASSET_LOADER) }
        resourceLoader = ResourceLoader(engine, true).also { resources.created(FilamentResource.RESOURCE_LOADER) }
        testResourceLoader = ResourceLoader(engine, true).also { resources.created(FilamentResource.TEST_RESOURCE_LOADER) }

        // UiHelper: replaces manual SurfaceTextureListener.
        // isOpaque = false → requests a translucent EGL surface config, which combined
        // with clearColor α=0 gives a fully transparent overlay over the camera feed.
        // We also explicitly set textureView.isOpaque = false here because TextureView
        // defaults to opaque=true; without this Android's compositor blends incorrectly
        // and the TextureView covers the GLSurfaceView as solid black.
        textureView.isOpaque = false
        uiHelper = UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).also { h ->
            // Marked before attachTo(): a throw part-way through attaching still gets detach().
            resources.created(FilamentResource.UI_HELPER)
            h.isOpaque = false
            h.renderCallback = object : UiHelper.RendererCallback {
                override fun onNativeWindowChanged(surface: android.view.Surface) {
                    swapChain?.let { engine.destroySwapChain(it) }
                    // CONFIG_TRANSPARENT allocates an alpha channel in the Filament
                    // framebuffer so clearing to (0,0,0,0) actually produces transparent
                    // pixels — without this flag the clear alpha is ignored and the
                    // surface appears as solid black over the camera feed.
                    swapChain = engine.createSwapChain(surface, SwapChainFlags.CONFIG_TRANSPARENT)
                    DevLog.d(TAG) { "SwapChain created via UiHelper (transparent)" }
                }
                override fun onDetachedFromSurface() {
                    swapChain?.let { engine.destroySwapChain(it) }
                    swapChain = null
                    DevLog.d(TAG) { "SwapChain destroyed (surface detached)" }
                }
                override fun onResized(width: Int, height: Int) {
                    view.viewport = Viewport(0, 0, width, height)
                    DevLog.d(TAG) { "Viewport resized: ${width}×${height}" }
                }
            }
            h.attachTo(textureView)
        }

        initialized = true
        DevLog.d(TAG) { "Initialised" }
    }

    private fun isTestKey(key: String) = key.startsWith(TEST_GRID_KEY_PREFIX)

    /**
     * Logging only: a preload for [key] finished ([ok]) or failed. Real models leave the stuck-loading
     * watch on failure; test-grid keys are counted and one summary line is written when the batch settles.
     */
    private fun settlePreload(key: String, ok: Boolean, ticket: ModelLoadTracker.Ticket? = null) {
        if (!isTestKey(key)) {
            if (ok) app.surrealar.util.ArResourceStats.modelPreloadsSucceeded.incrementAndGet()
            else app.surrealar.util.ArResourceStats.modelPreloadsFailed.incrementAndGet()
            if (!ok) loadStartMs.remove(key)
            loadingPaths.remove(key)
            ticket?.let { loadTracker.ended(it) }   // frees the key for the next request on every outcome
            // An edit or relink that arrived while this load ran: apply it now (placement update, or
            // reload if the file changed). Skipped once the renderer is gone.
            pendingPreloads.remove(key)?.let { p ->
                if (initialized) preload(key, p.filePath, p.scope, p.placement, p.resolved)
            }
            return
        }
        var summary: String? = null
        synchronized(testBatchLock) {
            if (ok) testPreloadOk++ else testPreloadFailed++
            testPreloadPending = (testPreloadPending - 1).coerceAtLeast(0)
            if (testPreloadPending == 0) {
                summary = "Test grid preload finished ok=$testPreloadOk failed=$testPreloadFailed"
                testPreloadOk = 0
                testPreloadFailed = 0
            }
        }
        summary?.let { DiagnosticsLogger.i(DIAG, it) }
    }

    // -------------------------------------------------------------------------
    // Asset loading

    /**
     * Begin async loading of the GLB at [filePath] for the anchor identified by [key].
     * Idempotent — subsequent calls with the same key are silently ignored.
     */
    fun preload(key: String, filePath: String, scope: CoroutineScope,
                placement: ModelPlacement = ModelPlacement(),
                resolved: ResolvedPlacement = ResolvedPlacement.IDENTITY) {
        if (!initialized) {
            if (!loggedNotInitialized) {
                loggedNotInitialized = true
                DiagnosticsLogger.w(DIAG, "Model preload skipped: renderer not initialized firstKey=$key furtherKeysLogged=false")
            }
            return
        }
        desiredPlacements[key] = placement
        desiredResolved[key] = resolved
        anchorAssets[key]?.let { cached ->
            when (if (isTestKey(key)) CachedModelAction.NONE
                  else cachedModelAction(cached.filePath, cached.placement, filePath, placement)) {
                // Same file + unchanged scalar key: still refresh the render transform if the authoritative
                // resolved placement changed (placement and resolved move together, but guard anyway).
                CachedModelAction.NONE -> { if (cached.resolved != resolved) updatePlacement(key, placement, resolved); return }
                // Same file: no reload; the new placement must still reach the render transform.
                CachedModelAction.UPDATE_PLACEMENT -> { updatePlacement(key, placement, resolved); return }
                CachedModelAction.RELOAD -> {
                    // Same coordinate, different model (relinked): the cached GLB is the old model.
                    DiagnosticsLogger.i(DIAG, "Model relinked: reloading key=$key file=${LogPrivacy.file(filePath)}")
                    forgetModel(key)
                }
            }
        }
        desiredPlacements[key] = placement // forgetModel on relink clears the old intent.
        desiredResolved[key] = resolved
        // Real models: the tracker allows one load per key and remembers the wanted file + generation
        // (loadingKeys mirrors it for the diagnostics). Test-grid pins keep the plain loadingKeys guard.
        val ticket = if (isTestKey(key)) null
                     else (loadTracker.request(key, filePath) as? ModelLoadTracker.Request.Start)?.ticket
        val start = if (ticket != null) { loadingKeys.add(key); true } else isTestKey(key) && loadingKeys.add(key)
        if (!start) {
            // A load for this key is in flight; it was started with the placement/file known then.
            // Re-apply this request when it finishes so an edit or relink made meanwhile isn't lost.
            if (!isTestKey(key)) pendingPreloads[key] = PendingPreload(filePath, placement, resolved, scope)
            DevLog.d(TAG) { "preload($key) deferred — already in loadingKeys" }
            return
        }
        loadingPaths[key] = filePath
        val testKey = isTestKey(key)
        val fileName = File(filePath).name
        // One op= id per real model load, on its start and outcome lines (diagnostics only).
        val op = if (testKey) null else DiagIds.next(DiagIds.OP)
        val ar = ArSessionDiagnostics.sessionId
        if (testKey) {
            synchronized(testBatchLock) { testPreloadPending++ }
            // Per test pin: logcat only (the batch summary goes to the file).
            app.surrealar.util.DevLog.d(TAG) { "preload start key=$key" }
        } else {
            // No file stat here (main thread); OpenInARFragment's "preload dispatch" line has the file facts.
            loadStartMs[key] = SystemClock.elapsedRealtime()
            stuckLogged.remove(key)
            app.surrealar.util.ArResourceStats.modelPreloadsStarted.incrementAndGet()
            DiagnosticsLogger.i(DIAG, "Model preload started key=$key op=$op ar=${ar ?: "unknown"} file=${LogPrivacy.file(fileName)}")
        }
        ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.LOADING)
        scope.launch {
            try {
                preloadSemaphore.withPermit {
                    val bytes = withContext(Dispatchers.IO) {
                        try {
                            File(filePath).readBytes()
                        } catch (oom: OutOfMemoryError) {
                            throw java.io.IOException("Out of memory reading model file " +
                                "(${File(filePath).length()} bytes)", oom)
                        }
                    }
                    // Eagerly index only small geometry. Larger geometry is built on demand.
                    val preflight = ModelGeometryAvailability.preflight(testKey, fileName, bytes.size)
                    val (pickIndex, availability) = if (preflight == ModelGeometryAvailability.READY) {
                        if (bytes.size > ModelGeometryAvailability.EAGER_FILE_BYTES)
                            null to ModelGeometryAvailability.INDEX_CAPACITY
                        else geometryBuildSemaphore.withPermit {
                            withContext(Dispatchers.Default) {
                                val (index, state) = buildGeometry(bytes, ModelGeometryAvailability.EAGER_VERTICES,
                                    ModelGeometryAvailability.EAGER_TRIANGLES)
                                index to if (state == ModelGeometryAvailability.MESH_LIMIT)
                                    ModelGeometryAvailability.INDEX_CAPACITY else state
                            }
                        }
                    } else null to preflight
                    // Hash eligible rendered bytes even when the index is deferred or evicted.
                    val indexedSha256 = if (preflight == ModelGeometryAvailability.READY)
                        withContext(Dispatchers.Default) { geometryHash(bytes) } else null
                    DevLog.d(TAG) { "preload($key) IO done — ${bytes.size}B read" }
                    withContext(Dispatchers.Main) {
                        if (!initialized) {
                            // Lifecycle cancellation: the user left AR before the GLB finished loading.
                            if (testKey) app.surrealar.util.DevLog.d(TAG) { "preload aborted key=$key reason=\"renderer destroyed while loading\"" }
                            else DiagnosticsLogger.w(DIAG, "Model preload aborted: renderer destroyed while loading key=$key op=$op")
                            ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.FAILED, "lifecycle_cancelled")
                            loadingKeys.remove(key)
                            settlePreload(key, ok = false, ticket)
                            return@withContext
                        }
                        if (ticket != null && !loadTracker.isCurrent(ticket)) {
                            // Deleted, unlinked or relinked while the file was being read: the asset is
                            // never created (nothing to destroy mid-upload); a newer request is re-issued
                            // by settlePreload. Checked and published with no suspension in between.
                            DiagnosticsLogger.i(DIAG, "Model load discarded: request superseded key=$key op=$op file=${LogPrivacy.file(fileName)}")
                            ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.SKIPPED, "superseded")
                            loadingKeys.remove(key)
                            settlePreload(key, ok = false, ticket)
                            return@withContext
                        }
                        val buffer = ByteBuffer.wrap(bytes)
                        // createAsset parses the GLB/GLTF; null means parse / asset creation failed.
                        val asset = assetLoader.createAsset(buffer)
                        if (asset == null) {
                            DiagnosticsLogger.e(DiagTags.MODEL, DiagLine.of(DiagEvents.MODEL_LOAD, "result" to "FAILED",
                                "reason" to "filament_asset_failed", DiagEvents.K_OP to op, DiagEvents.K_AR to ar,
                                extra = "key=$key file=${LogPrivacy.file(fileName)} ext=${fileName.substringAfterLast('.', "").lowercase()} sizeBytes=${bytes.size}",
                                text = "Model preload failed: GLB parse or asset creation failed"))
                            ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.FAILED, "filament_asset_failed")
                            loadingKeys.remove(key)
                            settlePreload(key, ok = false, ticket)
                            return@withContext
                        }
                        app.surrealar.util.ArResourceStats.filamentAssetsCreated.incrementAndGet()
                        loaderFor(key).asyncBeginLoad(asset)
                        asset.releaseSourceData()
                        val indexCost = pickIndex?.let { GeometryIndexBudget.estimate(it.mesh.vertexCount, it.mesh.triangleCount) } ?: 0L
                        val indexAllowed = pickIndex != null && admitGeometry(key, indexCost, allowEviction = false)
                        anchorAssets[key] = CachedAsset(asset, placement = desiredPlacements[key] ?: placement,
                            resolved = desiredResolved[key] ?: resolved, filePath = filePath,
                            pickIndex = if (indexAllowed) pickIndex else null,
                            geometryAvailability = if (pickIndex != null && !indexAllowed)
                                ModelGeometryAvailability.INDEX_CAPACITY else availability,
                            indexedSha256 = indexedSha256,
                            indexBytes = if (indexAllowed) indexCost else 0L,
                            indexLastUsed = ++indexClock)
                        loadingKeys.remove(key)
                        loadingPaths.remove(key)
                        if (testKey) app.surrealar.util.DevLog.d(TAG) { "preload success key=$key entities=${asset.entities.size}" }
                        else DiagnosticsLogger.i(DiagTags.MODEL, DiagLine.of(DiagEvents.MODEL_LOAD, "result" to "OK",
                            DiagEvents.K_OP to op, DiagEvents.K_AR to ar, extra = "key=$key entities=${asset.entities.size}",
                            text = "Model preload succeeded"))
                        ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.READY)
                        settlePreload(key, ok = true, ticket)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Scope cancelled (screen left): not a model failure. Same cleanup, no error line.
                loadingKeys.remove(key)
                ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.FAILED, "lifecycle_cancelled")
                settlePreload(key, ok = false, ticket)
                throw e
            } catch (e: Exception) {
                loadingKeys.remove(key)
                if (testKey) DiagnosticsLogger.e(DIAG, "Model preload failed key=$key file=${LogPrivacy.file(fileName)}", e)
                else DiagnosticsLogger.e(DiagTags.MODEL, DiagLine.of(DiagEvents.MODEL_LOAD, "result" to "FAILED",
                    "reason" to LogPrivacy.errorType(e), DiagEvents.K_OP to op, DiagEvents.K_AR to ar,
                    extra = "key=$key file=${LogPrivacy.file(fileName)}", text = "Model preload failed"), e)
                ArSessionDiagnostics.setStatus(key, ArSessionDiagnostics.ModelStatus.FAILED, "parse_failed")
                settlePreload(key, ok = false, ticket)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Rendering

    /**
     * Pump [ResourceLoader.asyncUpdateLoad] and advance any LOADING assets to IN_SCENE once
     * all pending GPU uploads are complete.  Must be called from the main thread every
     * Choreographer frame — even when [renderFrame] is skipped because there are no poses
     * or the Filament surface is not yet ready.  Separating pumping from rendering means
     * model assets begin loading as soon as [preload] is called, regardless of whether
     * ARCore anchors are tracking or the TextureView surface has been created.
     *
     * @param poses The current set of model poses; used to (a) remove stale test-grid assets
     *              and (b) call `scene.addEntities` / [TransformManager.setTransform] for each
     *              asset that has just finished uploading.
     */
    fun tickAndApplyLoads(
        poses: List<ModelPose>,
        visibleKeys: Set<String> = poses.mapTo(HashSet()) { it.key },
        /**
         * Test-grid keys whose anchors still exist even if not tracking this frame. Their assets are
         * kept; only keys absent from both [poses] and this set are treated as cleared.
         */
        liveTestKeys: Set<String> = emptySet(),
    ) {
        if (!initialized) return

        tickCount++
        val logThisFrame = (tickCount % 60L) == 0L  // log once per ~second at 60 fps

        resourceLoader.asyncUpdateLoad()
        testResourceLoader.asyncUpdateLoad()
        // Progress per loader: user models are judged only by their own loader.
        val progress  = resourceLoader.asyncGetLoadProgress()
        val testProgress = testResourceLoader.asyncGetLoadProgress()
        val allLoaded = progress >= 1.0f
        val allTestLoaded = testProgress >= 1.0f

        // Developer trace: one aggregated logcat line per ~second (debug builds only), built only then.
        val trace: StringBuilder? = if (logThisFrame && DevLog.enabled) StringBuilder() else null
        if (trace != null) {
            val states = anchorAssets.entries.joinToString { (k, v) ->
                "$k→${if (v.addedToScene) "IN_SCENE" else "LOADING"}"
            }
            trace.append("tick#$tickCount  poses=${poses.size}  cached=${anchorAssets.size}" +
                    "  loading=${loadingKeys.size}  progress=${"%.2f".format(progress)}" +
                    "  testProgress=${"%.2f".format(testProgress)}" +
                    "  allLoaded=$allLoaded  swapChain=${swapChain != null}" +
                    "  ready=${uiHelper.isReadyToRender}" +
                    if (anchorAssets.isNotEmpty()) "  assets=[$states]" else "  assets=[]")
        }
        if (logThisFrame) {
            checkStuckLoading(progress)
            // Refresh retained gauges once per ~second (not per frame): a few volatile writes and one
            // small sum over the (few) cached assets. Cumulative counters are updated at their events.
            val stats = app.surrealar.util.ArResourceStats
            stats.activeFilamentAssets = anchorAssets.size.toLong()
            stats.pendingAsyncLoads = loadingKeys.size.toLong()
            stats.liveNativeResources = resources.liveResources.size.toLong()
            stats.retainedGeometryIndexBytes = anchorAssets.values.sumOf { it.indexBytes }
        }

        // Remove stale test-grid assets when their anchors are gone (so "Clear Tests" actually
        // removes already-added entities). A key with no pose this frame but a live anchor is NOT
        // stale: right after a Stored/Terrain respawn the new anchors are not tracking yet, and
        // deleting the assets then left the grid's labels with no models (they were never reloaded).
        val activeKeys    = poses.asSequence().map { it.key }.toHashSet().apply { addAll(liveTestKeys) }
        val staleTestKeys = anchorAssets.keys.filter {
            it.startsWith(TEST_GRID_KEY_PREFIX) && it !in activeKeys
        }
        if (staleTestKeys.isNotEmpty()) {
            // Stale assets that have not yet been fully added to the scene may still be
            // in the ResourceLoader's upload queue. Calling destroyAsset() on an asset
            // that is currently being uploaded triggers a PreconditionPanic — cancel all
            // pending loads first, then re-start loads for non-stale unfinished assets.
            val anyStillLoading = staleTestKeys.any { anchorAssets[it]?.everAddedToScene == false }
            if (anyStillLoading) {
                // Test-grid loader only — real models' texture decodes are untouched.
                testResourceLoader.asyncCancelLoad()
            }
            staleTestKeys.forEach { key ->
                val cached = anchorAssets.remove(key) ?: return@forEach
                if (cached.addedToScene) {
                    scene.removeEntities(cached.asset.entities)
                }
                runCatching { assetLoader.destroyAsset(cached.asset) }
                    .onSuccess { app.surrealar.util.ArResourceStats.filamentAssetsDestroyed.incrementAndGet() }
                    .onFailure { DiagnosticsLogger.w(DIAG, "Test grid stale asset destroy failed key=$key", it) }
                loadingKeys.remove(key)
            }
            app.surrealar.util.DevLog.d(TAG) { "stale test assets removed n=${staleTestKeys.size}" }
            if (anyStillLoading) {
                // Re-start uploads for non-stale assets whose loads were interrupted above.
                // Only assets that never reached the scene: a model the user merely HID
                // (addedToScene=false) already finished uploading, and re-submitting it to
                // asyncBeginLoad would re-upload its resources.
                var restartFailed = 0
                var firstRestartError: Throwable? = null
                for ((key, cached) in anchorAssets) {
                    if (key.startsWith(TEST_GRID_KEY_PREFIX) && !cached.everAddedToScene) {
                        runCatching { testResourceLoader.asyncBeginLoad(cached.asset) }
                            .onFailure { restartFailed++; if (firstRestartError == null) firstRestartError = it }
                    }
                }
                if (restartFailed > 0) {
                    DiagnosticsLogger.w(DIAG, "Test grid asset load restart failed n=$restartFailed", firstRestartError)
                }
            }
        }

        // Model-visibility: an asset that is no longer in [visibleKeys] (user hid it, or it fell out of
        // range/mode) is removed from the scene but kept cached (addedToScene=false) so re-showing it
        // re-adds instantly without reloading. A key that IS visible but has no pose this frame (its
        // anchor briefly stopped tracking) is left in the scene, holding its last transform — no flicker.
        for ((key, cached) in anchorAssets) {
            if (key.startsWith(TEST_GRID_KEY_PREFIX)) continue
            if (cached.addedToScene && key !in visibleKeys) {
                runCatching { scene.removeEntities(cached.asset.entities) }
                cached.addedToScene = false
                worldBounds.remove(key)
                DevLog.d(TAG) { "model $key → HIDDEN (removed from scene, kept cached)" }
            }
        }

        // Transition LOADING → IN_SCENE using a two-path gate:
        //   Path A (fast): asyncGetLoadProgress() reaches 1.0 — all decode tasks finished.
        //   Path B (fallback): per-asset ticksSinceLoad reaches MIN_TICKS_BEFORE_SCENE_ADD.
        //     Mesh buffers are uploaded synchronously inside asyncBeginLoad(), so after a small
        //     number of vsync ticks the GPU data is resident.  This fallback handles the case
        //     where Filament's decode thread pool is overwhelmed by many simultaneous loads
        //     (e.g., a large test grid), causing the global progress counter to stall below 1.0.
        for (pose in poses) {
            val cached = anchorAssets[pose.key]
            if (cached == null) {
                trace?.append("  | ${pose.key} not cached")
                continue
            }
            if (cached.filePath != pose.filePath) {
                if (cached.addedToScene) scene.removeEntities(cached.asset.entities)
                cached.addedToScene = false
                cached.pickMatrix = null
                worldBounds.remove(pose.key)
                continue
            }
            if (cached.addedToScene && cached.renderedScale != pose.coordScale) {
                scene.removeEntities(cached.asset.entities)
                cached.addedToScene = false
            }
            if (!cached.addedToScene) {
                cached.ticksSinceLoad++
                val readyByProgress = if (pose.key.startsWith(TEST_GRID_KEY_PREFIX)) allTestLoaded else allLoaded
                val readyByTicks    = cached.ticksSinceLoad >= MIN_TICKS_BEFORE_SCENE_ADD
                if (!readyByProgress && !readyByTicks) {
                    trace?.append("  | ${pose.key} LOADING ticks=${cached.ticksSinceLoad}/$MIN_TICKS_BEFORE_SCENE_ADD")
                    continue
                }
                val reason = if (readyByProgress) "progress=1.0" else "ticks=${cached.ticksSinceLoad}"
                // §9: a torn or corrupt canonical placement is not drawn (no invented placement). Surface
                // the fault once and leave the model out of the scene (test-grid assets have no canonical).
                if (!pose.key.startsWith(TEST_GRID_KEY_PREFIX) && !cached.resolved.renderable) {
                    worldBounds.remove(pose.key)
                    if (unrenderableLogged.add(pose.key)) DiagnosticsLogger.e(DIAG,
                        "MODEL_PLACEMENT_UNRENDERABLE coordId=${pose.key} reason=\"${cached.resolved.statusReason}\"")
                    continue
                }
                cached.addedToScene = true
                cached.everAddedToScene = true
                loadStartMs.remove(pose.key)   // logging only: no longer a stuck-loading candidate
                scene.addEntities(cached.asset.entities)
                val bb = cached.asset.boundingBox
                val bbc = bb.center
                val bbh = bb.halfExtent
                val maxHalfExtent = maxOf(bbh[0], bbh[1], bbh[2])
                // Normalize scale ONLY for implausibly large models (wrong units, e.g. mm, or absolute
                // projected coordinates baked into the vertices). Real site/building models of a few
                // hundred metres must stay true scale — the old 50 m threshold shrank them to 1 m.
                val ns = ModelTransform.normalizationScale(maxHalfExtent)
                val isTestKey = pose.key.startsWith(TEST_GRID_KEY_PREFIX)
                if (!isTestKey) {
                    val f: (Float) -> String = { "%.2f".format(it) }
                    val fileName = pose.filePath.substringAfterLast('/')
                    val bounds = ModelBounds.fromCenterHalfExtent(bbc[0], bbc[1], bbc[2], bbh[0], bbh[1], bbh[2])
                    val placement = cached.placement
                    val origin = placement.placementOrigin
                    // MODEL_* lines once per model + placement + scale: re-adds after hide/unhide don't re-log.
                    // Keyed without the move shift and yaw, which change every frame while a model is dragged or turned.
                    val firstPlacementLog = placementLogged.add("${pose.key}#${placement.copy(moveEastM = 0f, moveNorthM = 0f, moveUpM = 0f, yawDeg = 0f).hashCode()}#${pose.coordScale}")

                    if (firstPlacementLog) DiagnosticsLogger.d(DIAG) { "MODEL_BOUNDS model=${LogPrivacy.file(fileName)} coordId=${pose.key} " +
                        "boundsMin=[${f(bounds.min.x)},${f(bounds.min.y)},${f(bounds.min.z)}] " +
                        "boundsMax=[${f(bounds.max.x)},${f(bounds.max.y)},${f(bounds.max.z)}] " +
                        "size=[${f(bounds.size.x)},${f(bounds.size.y)},${f(bounds.size.z)}] " +
                        "center=[${f(bounds.center.x)},${f(bounds.center.y)},${f(bounds.center.z)}] " +
                        "bottomCenter=[${f(bounds.bottomCenter.x)},${f(bounds.bottomCenter.y)},${f(bounds.bottomCenter.z)}] " +
                        "originToBottomCenterM=${f(bounds.originToBottomCenterM)}" }
                    // Warn only when the geometry is far from the origin AND the (default) ORIGIN/CENTER
                    // presets would leave it misplaced — steer the user to Bottom Center / Custom Offset.
                    if (bounds.originToBottomCenterM > ModelBounds.FAR_FROM_ORIGIN_M &&
                        (origin == ModelPlacementOrigin.ORIGIN || origin == ModelPlacementOrigin.CUSTOM)) {
                        if (firstPlacementLog) DiagnosticsLogger.w(DIAG, "MODEL_PLACEMENT_WARN model=${LogPrivacy.file(fileName)} " +
                            "originToBottomCenterM=${f(bounds.originToBottomCenterM)} " +
                            "hint=\"geometry far from origin; use Bottom Center or Custom Offset\"")
                        onModelPlacementWarning?.invoke(pose.key, fileName, bounds.originToBottomCenterM)
                    }

                    // Anchor point = the model-local point that should sit on the AR anchor, per preset.
                    // For CUSTOM it is the per-coordinate offset. The base correction is
                    //   R(180°Y) · S(effScale) · T(-anchorPoint)
                    // R(180°Y) points the model's GLTF +Z toward geodetic North in ARCore's EUS frame.
                    // Column-major: diag(-eff, eff, -eff, 1) with translation (eff·ap.x, -eff·ap.y, eff·ap.z, 1).
                    val customOffset = cached.resolved.originOffset
                    // Milestone B5: the rendered (and picked) correction matrix is built directly from the
                    // authoritative canonical placement (AuthoritativePlacement.fromCanonical, inside
                    // ResolvedPlacement.correctionMatrix) — no quaternion→Euler→quaternion round-trip (§6),
                    // double precision to the float[16] boundary (§8). Pinned bit-for-bit by
                    // CanonicalPlacementParityTest; renderable was verified above so this is non-null.
                    cached.correctionMatrix = cached.resolved.correctionMatrix(bounds, pose.coordScale, maxHalfExtent)
                    // Diagnostic fields derived from the same metadata and the canonical scale — not a
                    // second full transform (§25). The operator scale lives in the canonical adjustment; the
                    // base applies normalisation × global only (item 22), so effScale = ns · opScale · global.
                    val offsets = bounds.resolveOffsets(cached.resolved.placementOrigin, customOffset, cached.resolved.verticalOffsetM)
                    val ap = offsets.anchorPoint
                    val opScale = cached.resolved.canonical?.scale?.toFloat() ?: 1f
                    val effScale = ns * opScale * pose.coordScale
                    val nudge = offsets.nudge
                    val nudgeX = nudge.x
                    val nudgeY = nudge.y
                    val nudgeZ = nudge.z
                    val displayEuler = cached.resolved.canonical?.displayEulerDeg() ?: Triple(0.0, 0.0, 0.0)

                    // Scale audit: what the model will actually measure in the world. "trueScale" is the
                    // only correct state for real-world placement; anything else is called out so a
                    // too-big/too-small model can be traced to its cause from the export alone.
                    val worldSizeM = maxHalfExtent * 2f * effScale
                    val scaleCause = when {
                        ns != 1f -> "unit_normalized(halfExtent=${f(maxHalfExtent)}>${f(BB_NORMALIZE_THRESHOLD_M)})"
                        pose.coordScale != 1f -> "global_model_scale=${f(pose.coordScale)}"
                        opScale != 1f -> "per_model_scale=${f(opScale)}"
                        else -> "trueScale"
                    }
                    if (firstPlacementLog) {
                        val scaleMsg = "MODEL_SCALE model=${LogPrivacy.file(fileName)} coordId=${pose.key} fileSizeM=${f(maxHalfExtent * 2f)} " +
                            "worldSizeM=${f(worldSizeM)} effScale=${f(effScale)} ns=${"%.6f".format(ns)} " +
                            "perModel=${f(opScale)} global=${f(pose.coordScale)} state=$scaleCause"
                        if (scaleCause == "trueScale") DiagnosticsLogger.i(DIAG, scaleMsg) else DiagnosticsLogger.w(DIAG, scaleMsg)

                        DiagnosticsLogger.d(DIAG) { "MODEL_PLACEMENT model=${LogPrivacy.file(fileName)} coordId=${pose.key} origin=$origin " +
                            "anchorPoint=[${f(ap.x)},${f(ap.y)},${f(ap.z)}] " +
                            "computedOffset=[${f(-ap.x)},${f(-ap.y)},${f(-ap.z)}] " +
                            "customOffset=[${f(customOffset.x)},${f(customOffset.y)},${f(customOffset.z)}] " +
                            "nudge=[${f(nudgeX)},${f(nudgeY)},${f(nudgeZ)}] scale=${f(effScale)} " +
                            "yawCCW=${f(displayEuler.first.toFloat())} pitch=${f(displayEuler.second.toFloat())} roll=${f(displayEuler.third.toFloat())} " +
                            "anchorType=geospatial transformSource=anchor-driven" }
                    }
                }
                DevLog.d(TAG) { "pose ${pose.key} → ADDED TO SCENE ($reason)" +
                    "  entities=${cached.asset.entities.size}" +
                    "  bbCenter=(%.2f,%.2f,%.2f)  halfExtent=(%.2f,%.2f,%.2f)" +
                    "  ns=%.6f  northFacing=%b".format(
                        bbc[0], bbc[1], bbc[2], bbh[0], bbh[1], bbh[2],
                        ns, !isTestKey) }
            }
            // Asset is in scene — update its world transform every frame.
            val tm = engine.transformManager
            val ti = tm.getInstance(cached.asset.root)
            if (ti == 0) {
                // Per frame: logged once per key.
                DiagnosticsLogger.logOnChange(DIAG, "ar.notransform.${pose.key}", true, level = 'E') {
                    "Model positioning failed: root entity has no transform component key=${pose.key}"
                }
                continue
            }
            val cm = cached.correctionMatrix
            val world = if (cm != null) {
                FloatArray(16).also { Matrix.multiplyMM(it, 0, pose.worldMatrix, 0, cm, 0) }
            } else {
                pose.worldMatrix
            }
            tm.setTransform(ti, world)
            cached.poseTick = tickCount
            cached.renderedScale = pose.coordScale
            cached.renderedStoredAnchor = pose.storedHeightAnchor
            if (!isTestKey(pose.key)) {
                worldBounds[pose.key] = worldAabb(cached.asset, world)
                cached.pickMatrix = world.copyOf()
            }
        }
        trace?.let { t -> DevLog.d(TAG) { t.toString() } }
    }

    /**
     * Logging only (about once a second): warns once per real-model key that is still not in the scene
     * [STUCK_LOADING_MS] after its preload started. phase says where it is waiting.
     */
    private fun checkStuckLoading(progress: Float) {
        if (loadStartMs.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        for ((key, since) in loadStartMs) {
            val ageMs = now - since
            if (ageMs < STUCK_LOADING_MS || key in stuckLogged) continue
            stuckLogged.add(key)
            val cached = anchorAssets[key]
            val phase = when {
                key in loadingKeys -> "reading_or_parsing"
                cached == null -> "unknown"
                cached.ticksSinceLoad == 0 -> "awaiting_pose"
                else -> "uploading"
            }
            DiagnosticsLogger.w(DIAG, "Model stuck loading key=$key ageMs=$ageMs phase=$phase " +
                "progress=${"%.2f".format(progress)} ticks=${cached?.ticksSinceLoad ?: 0}")
        }
    }

    /**
     * Shows the real-world depth occluder built from [frame], or removes it when [frame] is null
     * (occlusion off / no depth yet). Main thread; call each Choreographer frame before [renderFrame].
     */
    internal fun updateOcclusion(frame: OcclusionFrame?) {
        if (!initialized) return
        occluder?.update(scene, frame)
    }

    /**
     * Follows ARCore's light estimate (null/invalid keeps the current lighting). Main thread; call each
     * Choreographer frame before [renderFrame]. Cheap when nothing changed.
     */
    internal fun updateLighting(estimate: ArLighting.Estimate?) {
        if (!initialized) return
        if (estimate == null && lighting != null) return
        applyLighting(ArLighting.next(estimate, lighting), force = false)
    }

    private fun applyLighting(state: ArLighting.State, force: Boolean) {
        lighting = state
        if (sunEntity != 0) {
            val lm = engine.lightManager
            val inst = lm.getInstance(sunEntity)
            if (inst != 0) {
                lm.setDirection(inst, state.sunDirection[0], state.sunDirection[1], state.sunDirection[2])
                lm.setColor(inst, state.sunColor[0], state.sunColor[1], state.sunColor[2])
                lm.setIntensity(inst, state.sunLux)
            }
        }
        // Rebuilding the IBL allocates on the native side — at most twice a second and only on real change.
        val now = android.os.SystemClock.elapsedRealtime()
        val prevSh = lastIblSh
        val rebuild = force || prevSh == null ||
            (now - lastIblRebuildMs >= 500L && ArLighting.shChangedEnough(prevSh, state.ambientSh))
        if (rebuild) {
            val ibl = IndirectLight.Builder()
                .irradiance(3, state.ambientSh)
                .intensity(state.ambientIntensity)
                .build(engine)
            scene.indirectLight = ibl
            indirectLight?.let { old -> runCatching { engine.destroyIndirectLight(old) } }
            indirectLight = ibl
            app.surrealar.util.ArResourceStats.iblRebuilds.incrementAndGet()
            lastIblSh = state.ambientSh.copyOf()
            lastIblRebuildMs = now
        }
        val source = if (state.fromEstimate) "arcore" else "fallback"
        DiagnosticsLogger.logOnChange(DIAG, "ar.light.source", source) { "AR light source changed source=$source" }
        if (force || now - lastLightLogMs >= 30_000L) {
            lastLightLogMs = now
            DiagnosticsLogger.d(DIAG) { "LIGHT_ESTIMATE source=$source " +
                "sunLux=${"%.0f".format(state.sunLux)} rawSun=${"%.2f".format(state.rawSunIntensity)} sunRgb=${"[%.2f,%.2f,%.2f]".format(state.sunColor[0], state.sunColor[1], state.sunColor[2])} " +
                "sunDir=${"[%.2f,%.2f,%.2f]".format(state.sunDirection[0], state.sunDirection[1], state.sunDirection[2])} " +
                "ambientDc=${"[%.2f,%.2f,%.2f]".format(state.ambientSh[0], state.ambientSh[1], state.ambientSh[2])}" }
        }
    }

    /**
     * Render one frame. Call from [android.view.Choreographer.FrameCallback.doFrame].
     *
     * Asset loading/management is handled separately in [tickAndApplyLoads], which must be
     * called every frame before this method.  [renderFrame] is responsible only for the
     * GPU rendering pass and may be skipped when there are no poses to draw.
     *
     * @param frameTimeNs Choreographer frame time (nanoseconds).
     * @param viewMatrix  ARCore view matrix (world → camera, column-major float[16]).
     * @param projMatrix  ARCore projection matrix (column-major float[16]).
     * @param hideModels  When true (ARCore camera not tracking — [viewMatrix] is stale), render a
     *                    transparent frame instead of drawing models at an out-of-date camera pose.
     *                    Assets stay cached and in [scene]; they reappear on the next normal frame.
     */
    fun renderFrame(
        frameTimeNs: Long,
        viewMatrix: FloatArray,
        projMatrix: FloatArray,
        hideModels: Boolean = false,
    ): Boolean {
        if (!initialized) return false

        val ready = uiHelper.isReadyToRender
        if (ready != lastReadyToRender) {
            DevLog.d(TAG) { "renderFrame: isReadyToRender changed → $ready  swapChain=${swapChain != null}" }
            lastReadyToRender = ready
        }
        if (!ready) return false
        val sc = swapChain ?: run {
            DiagnosticsLogger.every(DIAG, "ar.render.noswapchain", 10_000L, 'W') {
                "AR frame skipped: no swap chain while ready to render, models not drawn"
            }
            return false
        }

        // Camera — ARCore gives world→camera; Filament camera.setModelMatrix wants camera→world.
        // Guard against a degenerate view matrix (should not happen with a healthy ARCore session,
        // but a singular matrix would produce NaN/Inf values that trigger PreconditionPanic).
        val cameraWorld = FloatArray(16)
        if (!Matrix.invertM(cameraWorld, 0, viewMatrix, 0)) {
            DiagnosticsLogger.every(DIAG, "ar.render.singular", 10_000L, 'W') {
                "AR frame skipped: view matrix is singular"
            }
            return false
        }
        camera.setModelMatrix(cameraWorld)
        camera.setCustomProjection(
            DoubleArray(16) { i -> projMatrix[i].toDouble() },
            NEAR_PLANE, FAR_PLANE
        )

        val targetScene = if (hideModels) emptyScene else scene
        if (view.scene !== targetScene) view.scene = targetScene

        if (renderer.beginFrame(sc, frameTimeNs)) {
            renderer.render(view)
            renderer.endFrame()
            app.surrealar.util.ArResourceStats.onFrameRendered()
            return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // Cleanup

    /**
     * Release all Filament resources.
     * Engine.destroy() is deferred by 50 ms (same workaround as `ModelViewerActivity`)
     * to avoid the SIGABRT that occurs when the deferred UiHelper cleanup message runs
     * after the engine has already been destroyed.
     *
     * Destruction order matters:
     *  1. Cancel async loads; destroy all gltfio assets.
     *  2. Explicitly destroy [resourceLoader] and [assetLoader] — these gltfio objects hold
     *     native state and have JVM finalizers. If NOT destroyed here, the GC may invoke
     *     their finalizers after engine.destroy() → `utils::PreconditionPanic` (SIGABRT).
     *  3. Detach UiHelper (fires onDetachedFromSurface → destroySwapChain).
     *  4. Destroy remaining engine-owned objects (renderer, view, camera, scene).
     *  5. Deferred: engine.flushAndWait() + engine.destroy() after 50 ms so that any
     *     messages posted by UiHelper/DisplayHelper have already run on the main thread.
     *
     * Each native step runs only if [init] got as far as creating that object ([resources]), so this
     * is also the cleanup for a partial init. Idempotent: a second call (or one after a failed init)
     * finds nothing live and returns.
     */
    fun destroy() {
        if (!initialized && resources.isEmpty) return
        initialized = false
        val logFailure: (FilamentResource, Exception) -> Unit = { r, e ->
            DiagnosticsLogger.w(DIAG, "AR renderer teardown failed: $r destroy error", e)
        }

        if (resources.isLive(FilamentResource.RESOURCE_LOADER)) resourceLoader.asyncCancelLoad()
        if (resources.isLive(FilamentResource.TEST_RESOURCE_LOADER)) testResourceLoader.asyncCancelLoad()
        loadingKeys.clear()
        loadingPaths.clear()
        pendingPreloads.clear()
        desiredPlacements.clear()
        desiredResolved.clear()
        protectedGeometryKey = null
        geometryReservation = 0L
        worldBounds.clear()
        loadStartMs.clear()
        stuckLogged.clear()
        placementLogged.clear()
        unrenderableLogged.clear()
        DiagnosticsLogger.resetThrottles("ar.notransform.")
        DiagnosticsLogger.resetThrottles("ar.light.")
        synchronized(testBatchLock) { testPreloadPending = 0; testPreloadOk = 0; testPreloadFailed = 0 }
        anchorAssets.values.forEach { cached ->
            runCatching { scene.removeEntities(cached.asset.entities) }
            runCatching { assetLoader.destroyAsset(cached.asset) }
                .onSuccess { app.surrealar.util.ArResourceStats.filamentAssetsDestroyed.incrementAndGet() }
        }
        anchorAssets.clear()

        occluder?.destroy(scene)
        occluder = null

        if (sunEntity != 0) {
            runCatching { scene.remove(sunEntity) }
            runCatching { engine.lightManager.destroy(sunEntity) }
            runCatching { EntityManager.get().destroy(sunEntity) }
            sunEntity = 0
        }
        indirectLight?.let { ibl ->
            runCatching { scene.indirectLight = null }
            runCatching { engine.destroyIndirectLight(ibl) }
        }
        indirectLight = null
        lighting = null
        lastIblSh = null

        // Explicitly destroy gltfio utility objects BEFORE the engine.
        // Their JVM finalizers call back into native; if the engine is already
        // gone when finalizers run, Filament throws PreconditionPanic.
        resources.release(FilamentResource.RESOURCE_LOADER, logFailure) { resourceLoader.destroy() }
        resources.release(FilamentResource.TEST_RESOURCE_LOADER, logFailure) { testResourceLoader.destroy() }
        resources.release(FilamentResource.ASSET_LOADER, logFailure) { assetLoader.destroy() }
        // The material provider is caller-owned, so the asset loader's destroy() did not free it.
        // Order matches Filament's own ModelViewer: loader, then the provider's materials, then the
        // provider. Both must precede engine.destroy() — destroyMaterials() calls into the engine.
        // destroy() is attempted even if destroyMaterials() fails, so the native object is not
        // stranded by a material-level error.
        resources.release(FilamentResource.MATERIAL_PROVIDER, logFailure) {
            runCatching { materialProvider.destroyMaterials() }
                .onFailure { DiagnosticsLogger.w(DIAG, "AR renderer teardown failed: material destroy error", it) }
            materialProvider.destroy()
        }

        // Detach UiHelper — triggers onDetachedFromSurface() → destroySwapChain().
        resources.release(FilamentResource.UI_HELPER, logFailure) { uiHelper.detach() }
        // A detach that threw (or never reached the callback) must not leave the swap chain behind.
        swapChain?.let { sc ->
            if (resources.isLive(FilamentResource.ENGINE)) {
                runCatching { engine.destroySwapChain(sc) }
                    .onFailure { DiagnosticsLogger.w(DIAG, "AR renderer teardown failed: swap chain destroy error", it) }
            }
        }
        swapChain = null

        resources.release(FilamentResource.RENDERER, logFailure) { engine.destroyRenderer(renderer) }
        resources.release(FilamentResource.VIEW, logFailure) { engine.destroyView(view) }
        resources.release(FilamentResource.CAMERA, logFailure) { engine.destroyCameraComponent(cameraEntity) }
        resources.release(FilamentResource.CAMERA_ENTITY, logFailure) { EntityManager.get().destroy(cameraEntity) }
        cameraEntity = 0
        resources.release(FilamentResource.SCENE, logFailure) { engine.destroyScene(scene) }
        resources.release(FilamentResource.EMPTY_SCENE, logFailure) { engine.destroyScene(emptyScene) }

        // Defer engine.destroy() so any queued Filament main-thread messages
        // (e.g. from UiHelper's DisplayHelper) can run while the engine is still alive.
        if (resources.isLive(FilamentResource.ENGINE)) {
            val eng = engine
            resources.release(FilamentResource.ENGINE, logFailure) {
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        eng.flushAndWait()
                        eng.destroy()
                        DevLog.d(TAG) { "Engine destroyed" }
                    } catch (t: Throwable) {
                        DiagnosticsLogger.w(DIAG, "AR renderer teardown failed: Filament engine destroy error", t)
                    }
                }, 50)
            }
        }
        if (!resources.isEmpty) {
            DiagnosticsLogger.e(DIAG, "AR renderer teardown left native resources live=${resources.liveResources}")
        }

        DevLog.d(TAG) { "Destroyed" }
    }

    // -------------------------------------------------------------------------
    companion object {
        private const val TAG        = "ArFilamentRenderer"
        /** Dedicated tag for model-loading diagnostics — filter logcat by this tag. */
        const val DIAG               = "AR"
        /** Must match the near/far values used in ARCore's getProjectionMatrix() call. */
        private const val NEAR_PLANE = 0.1
        private const val FAR_PLANE  = 2000.0
        private const val TEST_GRID_KEY_PREFIX = "test_grid_"
        /** A real model still not in the scene this long after preload start is reported once. */
        private const val STUCK_LOADING_MS = 30_000L
        /**
         * Minimum number of [tickAndApplyLoads] calls that must occur after `asyncBeginLoad`
         * before an asset is added to the scene via the tick-based fallback path.
         * 5 ticks ≈ 83 ms at 60 fps — enough for mesh-buffer uploads queued inside
         * asyncBeginLoad() to drain through the Filament backend command queue.
         */
        private const val MIN_TICKS_BEFORE_SCENE_ADD = 5
        /**
         * Bounding-box half-extent threshold (metres) above which the model is assumed to be in
         * non-metric units (mm/cm) or to carry absolute projected coordinates, and is normalised to a
         * 1-metre reference size. 2 km (a 4 km model) is far beyond any real site or building, so
         * true-scale models are never shrunk; the old 50 m threshold shrank anything over 100 m.
         * Every load logs MODEL_SCALE with the resulting world size and the cause of any non-1 scale.
         */
        private const val BB_NORMALIZE_THRESHOLD_M = ModelTransform.NORMALIZE_HALF_EXTENT_M  // 2000 m, single-sourced in geokit-ar
    }
}
