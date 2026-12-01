package app.surrealar.ui.rendermap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.surrealar.R
import app.surrealar.coords.CoordinateSystemService
import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.util.diagnostics.MapRuntimeDiagnostics
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.Polyline
import com.google.android.gms.maps.model.PolylineOptions
import io.github.pennstatecs.geokit.grid.GridResult
import io.github.pennstatecs.geokit.grid.GridUnsupportedReason
import io.github.pennstatecs.geokit.grid.ProjectedGrid
import kotlin.math.cos
import kotlin.math.pow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The map's drawn overlays besides the coordinate glyphs: the survey meter grid (Off → Auto → Fine →
 * Coarse, spacing policy in [MapGrid], geometry from GeoKit [ProjectedGrid]), the point-label marker layer (Off → Name → Elevation → Distance, text in
 * [PointLabel]) with their Map Tools rows, and the (currently unused) boundary lines.
 *
 * Reads the coordinates and their visibility from [markers] and the live position from [liveLatLng];
 * holds no GoogleMap reference (taken from [map] per call). Grid/label modes are session state, stored
 * in [mapUiVm] when they change.
 */
internal class MapOverlayController(
    private val map: () -> GoogleMap?,
    private val context: () -> Context?,
    private val markers: CoordinateMarkerLayer,
    private val liveLatLng: () -> LatLng?,
    private val coordinateSystemService: CoordinateSystemService,
    private val conversionCache:MapConversionCache?=null,
    private val coordSystemSettings: () -> CoordinateSystemSettings,
    private val mapUiVm: MapUiStateViewModel,
    private val logMapEvent: (category: String, message: String) -> Unit,
    private val showSnackbar: (String) -> Unit,
    private val scope:()->kotlinx.coroutines.CoroutineScope,
) {
    private companion object {
        // Point-label safeguards: cap labelled points, hide at low zoom, throttle distance refreshes.
        const val LABEL_MAX_COUNT = 60
        const val LABEL_MIN_ZOOM = 14f
        const val LABEL_DISTANCE_THROTTLE_MS = 2000L
    }

    // Survey meter grid: cycles Off → Auto → Fine → Coarse. Session state via MapUiState.
    var gridMode = MapGridMode.OFF
        private set
    var currentGridSpacingM: Double? = null
        private set
    private var mapGridRow: View? = null
    private var txtMapGrid: TextView? = null
    private val gridLines = mutableListOf<Polyline>()
    /** Last reason GeoKit gave for not drawing the grid (logged once per change), null while drawn. */
    private var lastGridRefusal: GridUnsupportedReason? = null

    // Point labels (separate marker layer; glyph markers/clicks untouched). Session-only via MapUiState.
    var pointLabelMode = PointLabelMode.OFF
        private set
    private var mapLabelsRow: View? = null
    private var txtMapLabels: TextView? = null
    private val labelMarkers = mutableMapOf<String, Marker>()
    private val labelDescriptorCache = android.util.LruCache<String, BitmapDescriptor>(128)
    private val labelTexts=mutableMapOf<String,String>()
    private var gridJob:kotlinx.coroutines.Job?=null
    private var gridGeneration=0L
    private var gridIdentity:String?=null
    private var gridUnavailable:String?=null
    private var lastDistanceLabelMs = 0L
    private val boundaryLines = mutableListOf<Polyline>()
    private var showBoundaries = false

    private fun requireContext(): Context = checkNotNull(context()) { "Fragment not attached to a context." }

    /** Restores the session's grid/label modes before the views and map are wired. */
    fun restoreModes(grid: MapGridMode, labels: PointLabelMode) {
        gridMode = grid
        pointLabelMode = labels
    }

    /** Wires the Grid and Labels rows of the Map Tools panel. */
    fun bindViews(root: View) {
        mapGridRow = root.findViewById(R.id.btnMapGrid)
        txtMapGrid = root.findViewById(R.id.txt_map_grid)
        mapGridRow?.setOnClickListener { cycleGrid() }
        updateGridButton()
        mapLabelsRow = root.findViewById(R.id.btnMapLabels)
        txtMapLabels = root.findViewById(R.id.txt_map_labels)
        mapLabelsRow?.setOnClickListener { cycleLabels() }
        updateLabelsButton()
    }

    /** Camera settled: Auto grid spacing adapts to zoom/pan; labels re-apply the zoom gate. */
    fun onCameraIdle() {
        if (gridMode != MapGridMode.OFF) redrawGrid()
        if (pointLabelMode != PointLabelMode.OFF) applyPointLabels()   // zoom-gate + reconcile
    }

    /** Settings → Coordinates changed: elevation labels follow the new height system/units. */
    fun onCoordinateSettingsChanged() {
        if (pointLabelMode == PointLabelMode.ELEVATION || pointLabelMode==PointLabelMode.DISTANCE) runCatching { applyPointLabels() }
        if(gridMode!=MapGridMode.OFF)redrawGrid()
    }

    fun onPositionLost() { if(pointLabelMode==PointLabelMode.DISTANCE)applyPointLabels() }

    /** Distance labels follow the live position, throttled to avoid heavy marker rebuilds. */
    fun refreshDistanceLabelsIfDue() {
        if (pointLabelMode == PointLabelMode.DISTANCE) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastDistanceLabelMs >= LABEL_DISTANCE_THROTTLE_MS) {
                lastDistanceLabelMs = now
                try { applyPointLabels() } catch (e: Exception) { logFail("live.applyPointLabels", e) }
            }
        }
    }

    /**
     * The view (and its map) is going away: remove the grid lines and label markers, drop the label
     * cache and the toolbar row views. Modes are kept for the recreated view.
     */
    fun onDestroyView() {
        gridGeneration++;gridJob?.cancel();gridJob=null
        try { clearGrid(); removeAllPointLabels() } catch (e: Exception) { logFail("onDestroyView cleanup", e) }
        labelDescriptorCache.evictAll()
        boundaryLines.clear()
        mapGridRow = null; txtMapGrid = null; mapLabelsRow = null; txtMapLabels = null
    }

    // ── Grid / Boundary (unchanged internal logic) ─────────────────────────────

    /** Advances Off → Auto → Fine → Coarse → Off and redraws. */
    private fun cycleGrid() {
        gridMode = gridMode.next()
        mapUiVm.update { it.copy(gridMode = gridMode) }
        redrawGrid()
        logMapEvent("MAP", "Map grid mode changed mode=${gridMode.prefKey}")
        showSnackbar("Grid: ${MapGrid.buttonLabel(gridMode, currentGridSpacingM)}")
    }

    private fun clearGrid() {
        gridLines.forEach { try { it.remove() } catch (_: Exception) {} }
        gridLines.clear()
    }

    /**
     * Map scale at the camera centre in metres per **dp** — Google Web-Mercator formula. Android map
     * tiles are 256 dp at zoom 0, so 156543.03392·cos(lat)/2^zoom is per dp, not per physical pixel.
     */
    private fun metersPerDp(): Double {
        val cam = map()?.cameraPosition ?: return Double.NaN
        return 156543.03392 * cos(Math.toRadians(cam.target.latitude)) / 2.0.pow(cam.zoom.toDouble())
    }

    /**
     * Resolves the spacing for the current mode, redraws the meter grid, and refreshes the button.
     * Called on grid cycle and on camera-idle (so Auto spacing adapts to zoom).
     */
    fun onCameraMoving() {
        gridGeneration++;gridJob?.cancel();gridJob=null
        clearGrid();currentGridSpacingM=null;gridIdentity=null;gridUnavailable="Moving"
        updateGridButton()
    }

    fun redrawGrid() {
        gridJob?.cancel()
        val generation=++gridGeneration
        clearGrid()
        currentGridSpacingM=null;gridIdentity=null;gridUnavailable=null
        val owner=map()
        if(gridMode==MapGridMode.OFF || owner==null){updateGridButton();return}
        val spacing=MapGrid.spacingForMode(gridMode,MapGrid.autoSpacingMeters(metersPerDp())) ?: return
        val b=owner.projection.visibleRegion.latLngBounds
        val request=MapGrid.request(b.southwest.latitude,b.southwest.longitude,b.northeast.latitude,b.northeast.longitude,spacing)
        val settings=coordSystemSettings()
        val epoch=io.github.pennstatecs.geokit.datum.CoordinateEpoch.fromEpochMillis(System.currentTimeMillis())
        gridUnavailable="Generating";updateGridButton()
        gridJob=scope().launch {
            try {
                val drawing=withContext(kotlinx.coroutines.Dispatchers.Default){MapProjectedGrid.generate(request,settings,epoch)}
                val result=drawing.result
                if(generation!=gridGeneration || map()!==owner)return@launch
                when(result) {
                    is GridResult.Unsupported -> {
                        gridUnavailable=result.reason.name.lowercase().replace('_',' ')
                        if(result.reason!=lastGridRefusal)logMapEvent("MAP","Map grid not drawn reason="+result.reason)
                        lastGridRefusal=result.reason
                    }
                    is GridResult.Grid -> {
                        lastGridRefusal=null
                        val color=ContextCompat.getColor(requireContext(),R.color.map_grid_line)
                        for(line in result.eastingLines+result.northingLines) {
                            val options=PolylineOptions().color(color).width(1.5f).zIndex(0f)
                            line.vertices.forEach { options.add(LatLng(it.latDeg,it.lonDeg)) }
                            gridLines.add(owner.addPolyline(options))
                        }
                        if(gridLines.isEmpty())gridUnavailable="No lines in viewport"
                        else {gridUnavailable=null;gridIdentity=result.crs.name+" · "+drawing.note;currentGridSpacingM=result.spacingM}
                    }
                }
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){clearGrid();gridUnavailable="Grid unavailable";logFail("generate grid",e)}
            if(generation==gridGeneration && map()===owner) {
                updateGridButton()
                MapRuntimeDiagnostics.update { it.copy(lastGridSummary=MapRuntimeDiagnostics.gridSummary(
                    gridMode.label,currentGridSpacingM?.let(MapGrid::formatSpacing),gridLines.size,owner.cameraPosition.zoom)) }
            }
        }
    }

    /** Updates the Grid toolbar row label (e.g. "Auto 10 m"), active state, and content description. */
    private fun updateGridButton() {
        val text=when {
            gridMode==MapGridMode.OFF -> "Off"
            currentGridSpacingM==null -> "${gridMode.label}: ${gridUnavailable ?: "waiting"}"
            else -> "${gridIdentity ?: "UTM"} · ${MapGrid.formatSpacing(currentGridSpacingM!!)}"
        }
        txtMapGrid?.text=text
        mapGridRow?.contentDescription="Survey grid: $text. Tap to cycle grid mode."
        mapGridRow?.isActivated = gridMode != MapGridMode.OFF
    }

    // ── Point labels (separate marker layer) ────────────────────────────────────

    /** Advances Off → Name → Elevation → Distance → Off. */
    private fun cycleLabels() {
        pointLabelMode = pointLabelMode.next()
        mapUiVm.update { it.copy(pointLabelMode = pointLabelMode) }
        labelDescriptorCache.evictAll()
        updateLabelsButton()
        applyPointLabels()
        logMapEvent("MAP", "Map point labels changed mode=${pointLabelMode.prefKey}")
        showSnackbar("Labels: ${pointLabelMode.label}")
    }

    private fun updateLabelsButton() {
        txtMapLabels?.text = PointLabel.buttonLabel(pointLabelMode)
        mapLabelsRow?.contentDescription = PointLabel.contentDescription(pointLabelMode)
        mapLabelsRow?.isActivated = pointLabelMode != PointLabelMode.OFF
    }

    private fun removeAllPointLabels() {
        labelMarkers.values.forEach { try { it.remove() } catch (_: Exception) {} }
        labelMarkers.clear();labelTexts.clear()
    }

    /**
     * Reconciles the label-marker layer with the current mode + visible coordinates. Safeguards:
     * only visible points, capped at [LABEL_MAX_COUNT], hidden below [LABEL_MIN_ZOOM]. Label markers
     * carry the same coordinate-id tag as their glyph, so a tap still opens the selected-point card.
     * Glyph/selected/stakeout/current-location markers are never touched here.
     */
    fun applyPointLabels() {
        val map = map() ?: return
        if (pointLabelMode == PointLabelMode.OFF) {
            removeAllPointLabels()
            MapRuntimeDiagnostics.update { it.copy(lastLabelsSummary = MapRuntimeDiagnostics.labelsSummary("Off", 0, 0, null)) }
            return
        }
        if ((map.cameraPosition?.zoom ?: 0f) < LABEL_MIN_ZOOM) {
            removeAllPointLabels()
            MapRuntimeDiagnostics.update { it.copy(lastLabelsSummary = MapRuntimeDiagnostics.labelsSummary(pointLabelMode.label, 0, 0, "lowZoom")) }
            return
        }

        val live = liveLatLng()
        val distanceMode = pointLabelMode == PointLabelMode.DISTANCE
        val labelled = HashSet<String>()
        var count = 0
        for ((id, coord) in markers.coordinates) {
            if (count >= LABEL_MAX_COUNT) break
            if (markers.visibility[id] != true) continue
            val dist = if (distanceMode && live != null)
                markers.plottedPosition(id)?.let { calculateDistance(live, it) } else null
            // Elevation in the configured height reference and units (Settings → Coordinates).
            val elevText = if (pointLabelMode == PointLabelMode.ELEVATION) runCatching {
                (conversionCache?.details(coord,coordSystemSettings())?.first ?: coordinateSystemService.convertCoordinate(coord, coordSystemSettings()))
                    .let(MapCoordinatePresentation::height)
            }.getOrDefault("Height unavailable") else null
            val text = PointLabel.labelText(pointLabelMode, coord.name, null, dist, elevText,
                distanceText = dist?.let { coordinateSystemService.distanceText(it) }) ?: continue
            val pos = markers.plottedPosition(id) ?: continue
            val existing = labelMarkers[id]
            if(existing!=null && labelTexts[id]==text) {
                if(existing.position!=pos)existing.position=pos
                labelled.add(id);count++;continue
            }
            val descriptor=buildLabelDescriptor(text.take(160),cache=true) ?: continue
            if (existing == null) {
                map.addMarker(
                    MarkerOptions().position(pos).icon(descriptor)
                        .anchor(0.5f, 0f)   // label hangs just below the point/glyph tip
                        .zIndex(0.2f)
                )?.let { it.tag = id; labelMarkers[id] = it }
            } else {
                try { existing.position = pos; existing.setIcon(descriptor) } catch (_: Exception) {}
            }
            labelTexts[id]=text
            labelled.add(id)
            count++
        }
        // Drop labels for points no longer labelled (hidden/deleted/over cap/zoomed out).
        labelMarkers.keys.filter { it !in labelled }.forEach { labelMarkers.remove(it)?.remove();labelTexts.remove(it) }
        val visibleCount = markers.visibility.visibleCount
        val reason = if (distanceMode && live == null) "noLiveFix" else if (visibleCount > labelled.size) "cap/visibility" else null
        MapRuntimeDiagnostics.update {
            it.copy(lastLabelsSummary = MapRuntimeDiagnostics.labelsSummary(
                pointLabelMode.label, labelled.size, (visibleCount - labelled.size).coerceAtLeast(0), reason))
        }
    }

    /** Renders label text (1–2 lines) into a small bitmap with a translucent halo for readability. */
    private fun buildLabelDescriptor(text: String, cache: Boolean): BitmapDescriptor? {
        if (cache) labelDescriptorCache.get(text)?.let { return it }
        return try {
            val density = requireContext().resources.displayMetrics.density
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = androidx.core.content.ContextCompat.getColor(requireContext(), app.surrealar.R.color.map_label_text)
                textSize = 12f * density
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val lines = text.split("\n")
            val pad = 6f * density
            val fm = textPaint.fontMetrics
            val lineH = fm.descent - fm.ascent
            val width = (lines.maxOf { textPaint.measureText(it) } + pad * 2).toInt().coerceAtLeast(1)
            val height = (lineH * lines.size + pad * 2).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = androidx.core.content.ContextCompat.getColor(requireContext(), app.surrealar.R.color.map_label_bg)
            }
            canvas.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 6f * density, 6f * density, bgPaint)
            var y = pad - fm.ascent
            for (line in lines) { canvas.drawText(line, width / 2f, y, textPaint); y += lineH }
            BitmapDescriptorFactory.fromBitmap(bmp).also { if (cache) labelDescriptorCache.put(text,it) }
        } catch (e: Exception) { logFail("buildLabelDescriptor", e); null }
    }

    @Suppress("unused")   // not wired to any control yet (kept from the original fragment)
    private fun toggleBoundaryLines() {
        showBoundaries = !showBoundaries
        if (showBoundaries) drawBoundaryLines()
        else { boundaryLines.forEach { it.remove() }; boundaryLines.clear() }
    }

    private fun drawBoundaryLines() {
        try {
            val coords = markers.coordinates.values.filter { markers.visibility[it.id] == true }.sortedBy { it.timestamp }
            if (coords.size < 2) return
            for (i in 0 until coords.size - 1) {
                val s = markers.plottedPosition(coords[i].id) ?: continue
                val e = markers.plottedPosition(coords[i + 1].id) ?: continue
                try { map()?.addPolyline(PolylineOptions().add(s, e).color(0xFF2196F3.toInt()).width(3f).geodesic(true))
                    ?.let { boundaryLines.add(it) } } catch (_: Exception) {}
            }
            if (coords.size >= 3) {
                val s = markers.plottedPosition(coords.last().id) ?: return
                val e = markers.plottedPosition(coords.first().id) ?: return
                try { map()?.addPolyline(PolylineOptions().add(s, e).color(0xFF2196F3.toInt()).width(3f).geodesic(true)
                    .pattern(listOf(Dash(20f), Gap(10f))))?.let { boundaryLines.add(it) } } catch (_: Exception) {}
            }
        } catch (e: Exception) { logFail("drawBoundaryLines", e) }
    }
}
