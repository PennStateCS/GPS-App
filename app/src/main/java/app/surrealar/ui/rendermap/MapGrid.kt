package app.surrealar.ui.rendermap

import io.github.pennstatecs.geokit.grid.GeoViewport
import io.github.pennstatecs.geokit.grid.GridRequest
import io.github.pennstatecs.geokit.grid.GridSpacing

/**
 * Pure (Android-free) helpers for the survey meter grid: the display mode, "nice number" metric
 * spacing policy, and label formatting. The actual line drawing lives in `MapOverlayController`;
 * everything here is unit-testable.
 */
enum class MapGridMode(val label: String, val prefKey: String) {
    OFF("Off", "off"),
    AUTO("Auto", "auto"),
    FINE("Fine", "fine"),
    COARSE("Coarse", "coarse");

    fun next(): MapGridMode = when (this) {
        OFF -> AUTO
        AUTO -> FINE
        FINE -> COARSE
        COARSE -> OFF
    }

    companion object {
        val DEFAULT = OFF
        /** Resolves a persisted token (new prefKey or legacy enum name); unknown/null → [DEFAULT]. */
        fun fromPrefKey(value: String?): MapGridMode =
            entries.firstOrNull { it.prefKey.equals(value, true) || it.name.equals(value, true) } ?: DEFAULT
    }
}

/**
 * Pure helpers for the survey meter grid: mode → spacing policy (Auto / Fine / Coarse) over GeoKit's
 * nice-number spacing ([GridSpacing]) and label formatting. The grid geometry comes from GeoKit's
 * [io.github.pennstatecs.geokit.grid.ProjectedGrid]; the drawing lives in `MapOverlayController`.
 */
object MapGrid {

    /** Hard cap on grid lines per axis to keep the map readable and fast. */
    const val MAX_LINES_PER_AXIS = 80

    /** Target on-screen gap between Auto grid lines, dp. */
    const val AUTO_TARGET_DP = 110.0

    /**
     * Auto spacing: the "nice" spacing whose on-screen gap is closest (in ratio) to [targetDp] dp,
     * so lines sit roughly [targetDp] apart — neither too dense nor too sparse. Clamped to the
     * sequence ends.
     *
     * @param metersPerDp map scale at the view centre in metres per dp (156543.03 * cos(lat) / 2^zoom
     *   for Google Maps on Android, whose tiles are 256 dp)
     */
    fun autoSpacingMeters(metersPerDp: Double, targetDp: Double = AUTO_TARGET_DP): Double {
        if (metersPerDp <= 0.0 || metersPerDp.isNaN()) return GridSpacing.NICE_SPACINGS_M.first()
        return GridSpacing.nearest(targetDp * metersPerDp)
    }

    /**
     * Spacing (metres) for a mode given the current [autoSpacingMeters], or null for OFF.
     * FINE = one step smaller than Auto; COARSE = two steps larger (both clamped to the sequence).
     */
    fun spacingForMode(mode: MapGridMode, autoSpacingMeters: Double): Double? = when (mode) {
        MapGridMode.OFF -> null
        MapGridMode.FINE -> GridSpacing.step(autoSpacingMeters, -1)
        MapGridMode.COARSE -> GridSpacing.step(autoSpacingMeters, 2)
        MapGridMode.AUTO -> GridSpacing.step(autoSpacingMeters, 0)
    }

    /**
     * The GeoKit grid request for the visible bounds (degrees) at [spacingMeters]: one UTM zone/hemisphere
     * (the viewport centre's) for the whole grid, at most [MAX_LINES_PER_AXIS] lines per axis — a coarser
     * nice spacing is used when the chosen one would need more (the result reports it).
     */
    fun request(south: Double, west: Double, north: Double, east: Double, spacingMeters: Double): GridRequest =
        GridRequest(GeoViewport(south, west, north, east), spacingMeters,
            maxLinesPerAxis = MAX_LINES_PER_AXIS, coarsenToFit = true)

    /** Human label for a spacing: "0.5 m", "10 m", "1 km", "2 km". */
    fun formatSpacing(meters: Double): String {
        if (meters >= 1000.0) {
            val km = meters / 1000.0
            return trim(km) + " km"
        }
        return trim(meters) + " m"
    }

    /**
     * Full button text for a mode, e.g. "Off", "Auto 10 m", "Fine 5 m", "Coarse 50 m".
     * [spacingMeters] is the resolved spacing for the mode (null/OFF → just "Off").
     */
    fun buttonLabel(mode: MapGridMode, spacingMeters: Double?): String =
        if (mode == MapGridMode.OFF || spacingMeters == null) MapGridMode.OFF.label
        else "${mode.label} ${formatSpacing(spacingMeters)}"

    /** Accessibility description: current state + the next mode the tap will switch to. */
    fun contentDescription(mode: MapGridMode, spacingMeters: Double?): String {
        val nextWord = when (mode.next()) {
            MapGridMode.OFF -> "turn grid off"
            MapGridMode.AUTO -> "switch to auto grid"
            MapGridMode.FINE -> "switch to fine grid"
            MapGridMode.COARSE -> "switch to coarse grid"
        }
        val state = if (mode == MapGridMode.OFF || spacingMeters == null) {
            "Grid off"
        } else {
            "Grid ${mode.label.lowercase()}, ${formatSpacing(spacingMeters)}"
        }
        return "$state. Tap to $nextWord."
    }

    private fun trim(v: Double): String =
        if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
}
