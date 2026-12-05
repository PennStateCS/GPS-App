package app.surrealar.ui.openinar

import app.surrealar.domain.model.PlacementOperationId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.repository.mapper.toDomain
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.CanonicalWriteBase
import app.surrealar.ui.openinar.placement.canonicalWriteBase
import app.surrealar.domain.repository.ArDisplaySettingsRepository
import app.surrealar.domain.repository.ArVisibilitySettingsRepository
import app.surrealar.domain.repository.GnssReceiverSettingsRepository
import app.surrealar.gnss.bus.FixSwitchboard
import app.surrealar.settings.model.ArDisplaySettings
import app.surrealar.util.DiagnosticsLogger
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** AR model display modes. Selected = user-picked within range; Nearby = all within range; All = all. */
enum class ArVisibilityMode {
    SELECTED, NEARBY, ALL;
    companion object {
        fun from(s: String): ArVisibilityMode = runCatching { valueOf(s) }.getOrDefault(SELECTED)
    }
}

/** One row in the AR model-visibility bottom sheet. */
data class ArModelRow(
    val coordId: String,
    val name: String,
    val hasModel: Boolean,
    val distanceM: Double?,   // null when the current position is unknown
    val inRange: Boolean,
    val selected: Boolean,    // checkbox state (user's AR selection)
    val renderable: Boolean,  // would actually render under the current mode + range
    val status: String,       // "Has model" / "Missing model" / "Out of range"
)

/** Toolbar summary of AR model visibility. */
data class ArModelsSummary(
    val mode: ArVisibilityMode,
    val shown: Int,
    val nearby: Int,
    val total: Int,
    val rangeM: Double?,   // active range in metres; null = "all ranges". Ignored when mode == ALL.
) {
    /** Human phrase describing the mode + how range applies (for the sheet header). */
    val modeRangeText: String
        get() {
            val range = rangeM?.let { "within ${it.toInt()} m" } ?: "all ranges"
            return when (mode) {
                ArVisibilityMode.SELECTED -> "Selected · $range"
                ArVisibilityMode.NEARBY   -> "Nearby · $range"
                ArVisibilityMode.ALL      -> "All models · range ignored"
            }
        }
}

/**
 * A coordinate entity paired with its assigned 3D model's file path (if any).
 *
 * [modelId]       – the ID parsed from `icon = "model:<id>"`, null when no model is assigned.
 * [modelFilePath] – absolute path to the GLB/GLTF file; null when no model is assigned or
 *                   the model record has been deleted.
 */
data class CoordWithModel(
    val coordinate: CoordinateEntity,
    val modelId: String?,
    val modelFilePath: String?,
    /**
     * Resolved AR placement as the scalar operator-input/gesture view (per-coordinate override → model
     * default → identity). Non-authoritative: the AR screen keeps it for gesture state, change
     * detection and display; the render transform comes from [resolved].
     */
    val placement: ModelPlacement = ModelPlacement(),
    /**
     * The authoritative render-path placement (Milestone B5): the double-precision [CanonicalPlacement]
     * plus anchoring metadata. The renderer builds its correction matrix from this, not from [placement].
     */
    val resolved: app.surrealar.ui.openinar.placement.ResolvedPlacement =
        app.surrealar.ui.openinar.placement.ResolvedPlacement.IDENTITY,
    val plottedPosition: io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition = app.surrealar.coords.StoredDatum.plot(coordinate)
)

/**
 * ViewModel for [OpenInARFragment].
 *
 * Streams all saved coordinates from the database, enriching each entry with the
 * file path of its associated 3D model so the AR renderer can later load it.
 * Also owns UI state that should survive configuration changes: distance filter
 * and debug overlay visibility.
 */
@HiltViewModel
class OpenInARViewModel @Inject constructor(
    private val observeArCoordinateModels: ObserveArCoordinateModelsUseCase,
    private val arDisplayRepo: ArDisplaySettingsRepository,
    private val gnssReceiverRepo: GnssReceiverSettingsRepository,
    private val arVisibilityRepo: ArVisibilitySettingsRepository,
    private val fixSwitchboard: FixSwitchboard,
    private val saveModelMoveUseCase: SaveModelMoveUseCase,
) : ViewModel() {

    // ── Coordinate stream ─────────────────────────────────────────────────────

    /**
     * Live stream of every saved coordinate, each enriched with its associated
     * model file path (or null when the coordinate has no model assigned).
     *
     * Emits a new list whenever the `coordinates` table changes.
     */
    val coordsWithModels: StateFlow<List<CoordWithModel>> = observeArCoordinateModels()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyList()
        )

    // ── Distance filter ───────────────────────────────────────────────────────

    /** Defaults to index 1 (50 m) until the persisted setting is loaded in init. */
    private val _distanceFilterIndex = MutableStateFlow(1)

    /** Current maximum display distance in metres, or null for "show all". */
    val distanceFilterM: StateFlow<Double?> = _distanceFilterIndex
        .map { DISTANCE_FILTER_STEPS[it] }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 50.0)

    /** Human-readable label for the distance filter button. */
    val distanceFilterLabel: StateFlow<String> = _distanceFilterIndex
        .map { i ->
            when (DISTANCE_FILTER_STEPS[i]) {
                null  -> "📏 All"
                50.0  -> "📏 <50m"
                100.0 -> "📏 <100m"
                500.0 -> "📏 <500m"
                else  -> "📏 <${DISTANCE_FILTER_STEPS[i]!!.toInt()}m"
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "📏 <50m")

    internal class PlacementSaveOutcomeUnknown(cause:Throwable):IllegalStateException("Save outcome unknown; reopen AR and resume draft",cause)

    internal suspend fun registrationGeneration(): String = saveModelMoveUseCase.registrationGeneration()

    internal suspend fun reconcilePlacementDraft(context:android.content.Context,id:String):org.json.JSONObject? =
        RegistrationDraftStore.reconcileSave(context,id,::registrationGeneration) { op ->
            saveModelMoveUseCase.receipt(op)?.let {
                check(it.coordinateId==id) { "Receipt belongs to another point" };true
            } ?: false
        }

    internal fun saveJournaledMove(request:MoveSessionController.SaveRequest,
        journal:RegistrationDraftStore.SaveJournal,
        provenance:MoveSaveProvenance,onResult:(Result<Long>)->Unit) {
        val id=request.id
        // Resolve the authoritative base the move composes onto BEFORE claiming the save lease or writing
        // a journal (§7): a torn or invalid stored canonical record is refused here rather than silently
        // reconstructed into a valid-looking placement and persisted. Only a never-written (absent) record
        // falls back to the model-aware default.
        val expected=journal.anchor.toDomain()
        val baseCanonical=when(val b=expected.canonicalWriteBase { CanonicalPlacement.fromResolved(journal.placement.base) }) {
            is CanonicalWriteBase.Usable -> b.placement
            is CanonicalWriteBase.Rejected -> {
                onResult(Result.failure(IllegalStateException(
                    "Cannot save placement: the stored placement is ${b.reason}. Reset or reassign the model placement, then try again.")))
                return
            }
        }
        if(!RegistrationDraftStore.claimSave(id)) {
            onResult(Result.failure(IllegalStateException("Placement save already in progress")));return
        }
        val operation=PlacementOperationId.create(journal.generation)
        viewModelScope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val result=kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                var prepared=false
                try {
                    // Refuse to overwrite unresolved operations. A successful reconciliation
                    // of an earlier operation is not authorization to replay its adjustment.
                    check(registrationGeneration() == journal.generation) { "Coordinate database generation changed; reopen AR" }
                    RegistrationDraftStore.prepareSave(journal.context,journal.anchor,journal.modelId,
                        journal.hash,journal.pairs,journal.placement,operation,journal.generation)
                    prepared=true
                    // The move composes onto the point's authoritative canonical placement (baseCanonical,
                    // resolved and integrity-checked above before the lease/journal were taken).
                    val receipt=saveModelMoveUseCase.saveJournaled(operation,
                        expected,request.move,
                        maxOf(System.currentTimeMillis(),request.startedAtMs),journal.generation,baseCanonical)
                    // Commit is authoritative even if cleanup fails; the journal remains recoverable.
                    runCatching {
                        RegistrationDraftStore.reconcileClaimedSave(journal.context,id,::registrationGeneration) { op ->
                            check(op==operation);true
                        }
                    }.onFailure { DiagnosticsLogger.e(DIAG_MOVE,"Placement committed; journal cleanup deferred",it) }
                    check(registrationGeneration() == journal.generation) { "Coordinate database generation changed during save" }
                    Result.success(receipt.committedRevision)
                } catch(e:Exception) {
                    // A failed transaction may be ambiguous at the caller boundary. Resolve
                    // only from the durable receipt; leave the journal intact on read failure.
                    val receipt=try {
                        check(registrationGeneration() == journal.generation) { "Coordinate database generation changed; reopen AR" }
                        saveModelMoveUseCase.receipt(operation)
                    }
                    catch(readError:Exception) {
                        DiagnosticsLogger.e(DIAG_MOVE,"Placement save outcome unknown; reconcile draft",readError)
                        return@withContext Result.failure(PlacementSaveOutcomeUnknown(readError))
                    }
                    if(receipt!=null && receipt.coordinateId!=id)
                        return@withContext Result.failure(PlacementSaveOutcomeUnknown(e))
                    if(prepared) runCatching {
                        RegistrationDraftStore.reconcileClaimedSave(journal.context,id,::registrationGeneration) { op ->
                            check(op==operation); receipt!=null
                        }
                    }.onFailure { DiagnosticsLogger.e(DIAG_MOVE,"Placement journal cleanup deferred",it) }
                    if(receipt!=null) Result.success(receipt.committedRevision) else Result.failure(e)
                } finally { RegistrationDraftStore.releaseSave(id) }
            }
            if(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive==true) onResult(result)
        }
        // UNDISPATCHED enters the non-cancellable body before the caller can recreate the view.
        // The finally block owns the lease; do not release it from a stale completion callback.
    }

    fun cycleDistanceFilter() {
        _distanceFilterIndex.update { (it + 1) % DISTANCE_FILTER_STEPS.size }
    }

    /** Current distance-filter step index (for the range chips in the model sheet). */
    val distanceFilterIndex: StateFlow<Int> = _distanceFilterIndex.asStateFlow()

    /** Set the distance-filter step directly (range chips in the model sheet). */
    fun setDistanceFilterIndex(index: Int) {
        _distanceFilterIndex.value = index.coerceIn(0, DISTANCE_FILTER_STEPS.lastIndex)
    }

    // ── Debug overlay ─────────────────────────────────────────────────────────

    private val _debugVisible = MutableStateFlow(false)

    /** Whether the debug overlay panel is currently shown. */
    val debugVisible: StateFlow<Boolean> = _debugVisible.asStateFlow()

    /** Toggle debug overlay on/off. */
    fun toggleDebug() { _debugVisible.update { !it } }

    // ── Persisted AR display defaults (distance filter, debug overlay) ────────
    // Declared AFTER _distanceFilterIndex/_debugVisible: init blocks run in declaration order, and
    // the old init (above them) only worked because the DataStore read happened to suspend first.
    // Applied on open and again whenever the value changes in Settings (distinctUntilChanged), so a
    // Settings change reaches an AR screen still on the back stack without overriding in-AR choices.
    init {
        viewModelScope.launch {
            runCatching {
                arDisplayRepo.arDisplaySettings
                    .map { it.distanceFilterIndex to it.showDebugOverlay }
                    .distinctUntilChanged()
                    .collect { (filterIndex, debug) ->
                        _distanceFilterIndex.value = filterIndex.coerceIn(0, DISTANCE_FILTER_STEPS.lastIndex)
                        _debugVisible.value = debug
                    }
            }
        }
    }

    // ── AR debug visual toggles (runtime, reset each session) ─────────────────

    private val _showPlanes     = MutableStateFlow(false)
    private val _showPointCloud = MutableStateFlow(false)

    val showPlanes:     StateFlow<Boolean> = _showPlanes.asStateFlow()
    val showPointCloud: StateFlow<Boolean> = _showPointCloud.asStateFlow()

    fun togglePlanes()     { _showPlanes.update { !it } }
    fun togglePointCloud() { _showPointCloud.update { !it } }

    // ── Depth occlusion (runtime, off by default each session) ────────────────
    // Off by default: with occlusion on, the real ground also hides anything modelled BELOW it
    // (e.g. buried utilities), which is often exactly what a surveyor wants to see.
    private val _occlusionEnabled = MutableStateFlow(false)
    val occlusionEnabled: StateFlow<Boolean> = _occlusionEnabled.asStateFlow()
    fun toggleOcclusion() { _occlusionEnabled.update { !it } }

    // ── AR Display settings ───────────────────────────────────────────────────

    val arDisplaySettings: StateFlow<ArDisplaySettings> = arDisplayRepo.arDisplaySettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, ArDisplaySettings())

    /**
     * Persist the AR altitude mode chosen from the in-AR toolbar so it survives pause/resume and stays
     * in sync with the Settings screen. The fragment applies the change through its [arDisplaySettings]
     * collector; persisting here makes it durable — the toolbar previously flipped a transient local
     * flag that the collector silently reverted on the next emission. runCatching so a DataStore write
     * failure can never crash the toggle.
     */
    fun setAltitudeMode(mode: String) {
        viewModelScope.launch {
            runCatching {
                arDisplayRepo.setArDisplaySettings(
                    arDisplaySettings.value.copy(altitudeMode = AltitudePolicy.normalize(mode))
                )
            }
        }
    }

    // ── Companion ─────────────────────────────────────────────────────────────

    // ── AR model visibility (separate AR-only state; see ArVisibilitySettingsRepository) ──────────

    /** Current display mode (persisted). Default SELECTED. */
    val arVisibilityMode: StateFlow<ArVisibilityMode> = arVisibilityRepo.arVisibilityMode
        .map { ArVisibilityMode.from(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ArVisibilityMode.SELECTED)

    /** Whether AR visibility is customized (true) or derived from the map selection (false). */
    val arVisibilityCustomized: StateFlow<Boolean> = arVisibilityRepo.arVisibilityCustomized
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Current device position (lat, lon) for row distances; null with no live fix (switch / signal lost). */
    private val position: StateFlow<DoubleArray?> = fixSwitchboard.currentFix
        .map { fix -> fix?.let { doubleArrayOf(it.latDeg, it.lonDeg) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * Effective AR-visible coordinate ids. When the user hasn't customised AR visibility it derives
     * from the map selection (coordinate.renderEnabled); once customised it is the explicit AR set.
     * This is the checkbox state and the SELECTED-mode render set — read as a live mirror by the fragment.
     */
    val effectiveVisibleIds: StateFlow<Set<String>> = combine(
        arVisibilityRepo.arVisibilityCustomized,
        arVisibilityRepo.arVisibleIds,
        coordsWithModels,
    ) { customized, ids, coords ->
        ArVisibilityLogic.effectiveVisibleIds(coords, customized, ids)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** Reactive rows for the bottom sheet: model coordinates with distance, range, selection, status. */
    val arModelRows: StateFlow<List<ArModelRow>> = combine(
        coordsWithModels, position, distanceFilterM, arVisibilityMode, effectiveVisibleIds,
    ) { coords, pos, range, mode, visibleIds ->
        coords.filter { it.modelFilePath != null }.map { cwm ->
            val c = cwm.coordinate
            val dist = if (pos != null) Geodesic.distanceM(pos[0], pos[1], cwm.plottedPosition.latDeg, cwm.plottedPosition.lonDeg) else null
            val inRange = ArVisibilityLogic.inRange(mode, dist, range)
            val selected = c.id in visibleIds
            val renderable = ArVisibilityLogic.renderable(mode, inRange, selected)
            val status = if (!inRange) "Out of range" else "Has model"
            ArModelRow(c.id, c.name, hasModel = true, dist, inRange, selected, renderable, status)
        }.sortedBy { it.distanceM ?: Double.MAX_VALUE }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Toolbar summary (mode + counts + active range). */
    val arModelsSummary: StateFlow<ArModelsSummary> = combine(arModelRows, arVisibilityMode, distanceFilterM) { rows, mode, range ->
        ArModelsSummary(mode, shown = rows.count { it.renderable }, nearby = rows.count { it.inRange }, total = rows.size, rangeM = range)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ArModelsSummary(ArVisibilityMode.SELECTED, 0, 0, 0, null))

    /** Compact AR visibility state snapshot for the export (call on sheet open / AR start / change). */
    fun logArVisibilityState(trigger: String) {
        val rows = arModelRows.value
        val customized = arVisibilityCustomized.value
        DiagnosticsLogger.i("AR", "AR_VISIBILITY_STATE trigger=$trigger mode=${arVisibilityMode.value} " +
            "customized=$customized derivedFromMap=${!customized} visibleIds=${effectiveVisibleIds.value.size} " +
            "rangeM=${distanceFilterM.value?.toInt() ?: "all"} eligible=${rows.count { it.inRange }} " +
            "rendered=${rows.count { it.renderable }}")
    }

    init {
        // Emit AR_VISIBILITY_STATE after any visibility SETTING changes (mode / customized / selection /
        // range). Keyed on the settings signature only (not device position) so movement never spams it.
        viewModelScope.launch {
            combine(arVisibilityMode, arVisibilityCustomized, effectiveVisibleIds, distanceFilterM) { m, c, ids, r ->
                "$m|$c|${ids.size}|$r"
            }.distinctUntilChanged().drop(1).collect { logArVisibilityState("settings_changed") }
        }
    }

    private fun logVisibility(msg: String) = DiagnosticsLogger.i(
        "AR", "AR_VISIBILITY $msg mode=${arVisibilityMode.value} " +
            "eligible=${arModelRows.value.count { it.inRange }} total=${arModelRows.value.size}")

    fun setArVisibilityMode(mode: ArVisibilityMode) = viewModelScope.launch {
        logVisibility("reason=mode_changed newMode=$mode")
        arVisibilityRepo.setArVisibilityMode(mode.name)
    }

    /** Toggle one model's AR selection. First customisation seeds from the current effective set. */
    fun setArModelSelected(coordId: String, selected: Boolean) = viewModelScope.launch {
        val prev = coordId in effectiveVisibleIds.value
        logVisibility("reason=user_toggle coordId=$coordId prevVisible=$prev newVisible=$selected")
        val next = ArVisibilityLogic.toggle(effectiveVisibleIds.value, coordId, selected)
        arVisibilityRepo.setArVisibleIds(next)
        arVisibilityRepo.setArVisibilityCustomized(true)
    }

    /** Select every model currently within range (adds to the selection). */
    fun showAllNearbyArModels() = viewModelScope.launch {
        val nearby = arModelRows.value.filter { it.inRange }.map { it.coordId }.toSet()
        logVisibility("reason=show_all_nearby added=${nearby.size}")
        arVisibilityRepo.setArVisibleIds(effectiveVisibleIds.value + nearby)
        arVisibilityRepo.setArVisibilityCustomized(true)
    }

    /** Clear the AR selection (hide all). */
    fun hideAllArModels() = viewModelScope.launch {
        logVisibility("reason=hide_all previouslySelected=${effectiveVisibleIds.value.size}")
        arVisibilityRepo.setArVisibleIds(emptySet())
        arVisibilityRepo.setArVisibilityCustomized(true)
    }

    /** Revert to using the map selection (coordinate.renderEnabled) instead of a custom AR set. */
    fun resetArVisibilityToMapSelection() = viewModelScope.launch {
        logVisibility("reason=reset_to_map_selection")
        arVisibilityRepo.setArVisibilityCustomized(false)
    }

    companion object {
        /** Ordered distance-filter steps; null = show all pins regardless of distance. */
        val DISTANCE_FILTER_STEPS: List<Double?> = listOf(null, 50.0, 100.0, 500.0)
        /** Diagnostics tag for move-model lines (same AR tag as the other lines here). */
        private const val DIAG_MOVE = "AR"
    }
}

