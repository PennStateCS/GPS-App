package app.surrealar.architecture

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Phase 4 WP C (docs/geodesy/phase4-position-references.md): the display coordinate system (Settings →
 * Coordinates: State Plane, UTM, NAD83, beta frames, height references) must never change the WGS84 positions
 * that AR anchors, mock location, map markers and stakeout use. Those paths read the stored / live WGS84
 * latitude, longitude and ellipsoidal height directly; display conversions produce text only.
 *
 * This guard scans the position-path sources for calls into the display conversion. Narrow exceptions may format
 * display-only text (the AR point sheet and stakeout's vertical comparison); neither supplies a plotted position.
 */
class Wgs84PositionPathsGuardTest {

    private val root: File by lazy {
        listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
            ?: error("src/main/java not found from ${System.getProperty("user.dir")}")
    }

    private val positionPaths = listOf(
        "app/surrealar/ui/rendermap/StakeoutController.kt",
        "app/surrealar/ui/rendermap/CoordinateMarkerLayer.kt",
        "app/surrealar/ui/rendermap/LiveTrackingController.kt",
        "app/surrealar/gnss/mock/AndroidMockLocationPublisher.kt",
        "app/surrealar/ui/openinar/OpenInARFragment.kt",
    )

    private val displayConversion = Regex("""\b(convertCoordinate|convertFix|convertWgs84|elevationOfFix|elevationOfCoordinate)\s*\(|\bConvertedPosition\b|\.easting\b|\.northing\b""")

    /**
     * Display-only uses (label text), by file and a substring of the line. The AR point sheet now uses
     * `StoredDatum.plottedPosition`; stakeout's elevation conversion only formats its vertical readout.
     * Re-add an entry only with a comment saying why that line is text-only.
     */
    private val allowed = listOf(
        // This line formats an informational vertical-comparison label; it does not supply map/AR position.
        "app/surrealar/ui/rendermap/StakeoutController.kt" to "elevationOfFix",
    )

    @Test fun positionPaths_neverUseDisplayConversions() {
        val violations = mutableListOf<String>()
        for (rel in positionPaths) {
            val f = File(root, rel)
            assertTrue("missing $rel", f.isFile)
            f.readLines().forEachIndexed { i, line ->
                if (!displayConversion.containsMatchIn(line)) return@forEachIndexed
                if (allowed.any { (file, text) -> rel.endsWith(file) && line.contains(text) }) return@forEachIndexed
                violations += "$rel:${i + 1}: ${line.trim()}"
            }
        }
        assertTrue("Display conversions in WGS84 position paths:\n" + violations.joinToString("\n"), violations.isEmpty())
    }

    /**
     * The AR geo-item path takes position from the stored point's WGS84 plotted position
     * (`StoredDatum.plottedPosition`, a pure datum transform) and never from a display conversion.
     * Patterns are whitespace-tolerant so reformatting cannot fail this guard.
     */
    @Test fun theArGeoItemTakesPositionFromThePlottedWgs84Position() {
        val src = File(root, "app/surrealar/ui/openinar/OpenInARFragment.kt").readText()
        val i = src.indexOf("val newItems = items.map")
        assertTrue("AR GeoItem construction not found", i > 0)
        val sheet = src.substring(i, minOf(src.length, i + 1200))
        assertTrue("lat must come from plottedPosition",
            Regex("""lat\s*=\s*item\.plottedPosition\.latDeg""").containsMatchIn(sheet))
        assertTrue("lng must come from plottedPosition",
            Regex("""lng\s*=\s*item\.plottedPosition\.lonDeg""").containsMatchIn(sheet))
        assertTrue("alt must derive from plottedPosition.heightM",
            Regex("""item\.plottedPosition\.heightM""").containsMatchIn(sheet))
    }
}
