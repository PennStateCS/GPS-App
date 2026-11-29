package io.github.pennstatecs.geokit.grid

import io.github.pennstatecs.geokit.crs.AreaOfUse
import io.github.pennstatecs.geokit.crs.CrsDefinition
import io.github.pennstatecs.geokit.crs.CrsKind
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import io.github.pennstatecs.geokit.projection.SpcsProjection
import io.github.pennstatecs.geokit.projection.Utm
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * A geographic viewport in degrees (e.g. a map's visible bounds). It is not validated on construction:
 * [ProjectedGrid.generate] reports invalid, degenerate or antimeridian-crossing viewports as
 * [GridResult.Unsupported]. [westDeg] > [eastDeg] means the viewport crosses the antimeridian.
 */
public data class GeoViewport(
    val southDeg: Double,
    val westDeg: Double,
    val northDeg: Double,
    val eastDeg: Double,
) {
    /** Latitude of the viewport centre (mean of south and north). */
    public val centreLatDeg: Double get() = (southDeg + northDeg) / 2.0

    /** Longitude of the viewport centre (mean of west and east; meaningless across the antimeridian). */
    public val centreLonDeg: Double get() = (westDeg + eastDeg) / 2.0
}

/** Which projected CRS the whole grid is computed in. One CRS is used for every line and vertex. */
public sealed interface GridCrs {
    /**
     * WGS 84 / UTM in the zone of the viewport centre's longitude and the hemisphere of its latitude
     * (north for latitude ≥ 0). The zone and hemisphere are fixed for the whole viewport, even where it
     * extends into the next zone or across the equator.
     */
    public data object ViewportCentreUtm : GridCrs

    /** WGS 84 / UTM [zone] (1..60), [hemisphere] 'N' or 'S'. */
    public data class UtmZone(val zone: Int, val hemisphere: Char) : GridCrs {
        init {
            require(zone in 1..60) { "UTM zone must be between 1 and 60" }
            require(hemisphere == 'N' || hemisphere == 'S') { "Hemisphere must be 'N' or 'S'" }
        }
    }

    /**
     * Any projected [definition] of a [CrsRegistry] (e.g. an SPCS83 zone). It must be operational and have
     * an inverse in GeoKit, otherwise the result is [GridUnsupportedReason.UNSUPPORTED_CRS]. The viewport is
     * read as latitude/longitude in the definition's frame.
     */
    public data class Projected(val definition: CrsDefinition) : GridCrs
}

/**
 * A request for [ProjectedGrid.generate].
 *
 * @property viewport the geographic area to cover, in the selected projected CRS's reference frame.
 *   For UTM this is WGS84; for State Plane it is the definition's frame. No datum transformation is performed.
 *   Returned vertices use that same frame.
 * @property spacingM grid interval in projected (grid) metres; must be finite and > 0, else
 *   [GridUnsupportedReason.INVALID_SPACING]. Lines lie on exact multiples of the spacing.
 * @property crs the one projected CRS of the grid (default: UTM zone/hemisphere of the viewport centre).
 * @property maxLinesPerAxis the most constant-easting (and, separately, constant-northing) lines allowed.
 * @property coarsenToFit when the spacing would need more than [maxLinesPerAxis] lines, step to the next
 *   coarser [GridSpacing.NICE_SPACINGS_M] value that fits instead of returning
 *   [GridUnsupportedReason.TOO_MANY_LINES] (the result reports the spacing actually used).
 * @property maxExtentM the largest projected width or height of the viewport, metres; larger viewports are
 *   [GridUnsupportedReason.EXTENT_TOO_LARGE].
 * @property segmentsPerLine straight segments per grid line (vertices = segments + 1). A projected straight
 *   line is curved in latitude/longitude; a renderer drawing straight segments between the vertices is off
 *   by the chord error of each segment, which shrinks with the square of the segment length.
 * @property edgeSamplesPerSide points sampled along each viewport edge (corners included) to find the
 *   projected bounds; the edges of a latitude/longitude box are curves in the projection, so two corners are
 *   not enough. Between samples the bounds can fall short of the true edge by the curve's sagitta over one
 *   sample interval (well under a millimetre for a 2 km viewport, about 2 m for a 2° wide one with 16 samples).
 * @property domainMarginDeg how far (degrees) the viewport may extend beyond the CRS's area of use, e.g. into
 *   the neighbouring UTM zone or across the equator; beyond that the result is
 *   [GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN].
 */
public data class GridRequest(
    val viewport: GeoViewport,
    val spacingM: Double,
    val crs: GridCrs = GridCrs.ViewportCentreUtm,
    val maxLinesPerAxis: Int = DEFAULT_MAX_LINES_PER_AXIS,
    val coarsenToFit: Boolean = false,
    val maxExtentM: Double = DEFAULT_MAX_EXTENT_M,
    val segmentsPerLine: Int = DEFAULT_SEGMENTS_PER_LINE,
    val edgeSamplesPerSide: Int = DEFAULT_EDGE_SAMPLES_PER_SIDE,
    val domainMarginDeg: Double = DEFAULT_DOMAIN_MARGIN_DEG,
) {
    init {
        require(maxLinesPerAxis >= 1) { "maxLinesPerAxis must be at least 1" }
        require(maxExtentM.isFinite() && maxExtentM > 0.0) { "maxExtentM must be finite and > 0" }
        require(segmentsPerLine in 1..MAX_SEGMENTS_PER_LINE) { "segmentsPerLine must be in 1..$MAX_SEGMENTS_PER_LINE" }
        require(edgeSamplesPerSide in 2..MAX_EDGE_SAMPLES_PER_SIDE) { "edgeSamplesPerSide must be in 2..$MAX_EDGE_SAMPLES_PER_SIDE" }
        require(domainMarginDeg.isFinite() && domainMarginDeg >= 0.0) { "domainMarginDeg must be finite and >= 0" }
    }

    public companion object {
        /** Default line limit per axis (the survey map's historical cap). */
        public const val DEFAULT_MAX_LINES_PER_AXIS: Int = 80

        /** Default largest projected viewport width/height: 200 km. */
        public const val DEFAULT_MAX_EXTENT_M: Double = 200_000.0

        /** Default segments per line. */
        public const val DEFAULT_SEGMENTS_PER_LINE: Int = 8

        /** Default samples per viewport edge (odd, so the edge midpoints are sampled). */
        public const val DEFAULT_EDGE_SAMPLES_PER_SIDE: Int = 17

        /** Default allowance beyond the CRS area of use: 1°. */
        public const val DEFAULT_DOMAIN_MARGIN_DEG: Double = 1.0

        /** Upper bound of [segmentsPerLine]. */
        public const val MAX_SEGMENTS_PER_LINE: Int = 256

        /** Upper bound of [edgeSamplesPerSide]. */
        public const val MAX_EDGE_SAMPLES_PER_SIDE: Int = 1024
    }
}

/** Which grid coordinate is constant along a [GridLine]. */
public enum class GridAxis {
    /** A "vertical" line: easting = [GridLine.valueM], northing varies. */
    CONSTANT_EASTING,

    /** A "horizontal" line: northing = [GridLine.valueM], easting varies. */
    CONSTANT_NORTHING,
}

/** A vertex of a grid line, latitude/longitude in degrees in the grid CRS's frame. */
public data class GridVertex(val latDeg: Double, val lonDeg: Double)

/**
 * One grid line: [axis] coordinate = [valueM] (an exact multiple of the grid spacing) in the grid CRS;
 * [vertices] run from the minimum to the maximum of the other coordinate across the projected bounds.
 */
public data class GridLine(val axis: GridAxis, val valueM: Double, val vertices: List<GridVertex>)

/** Projected bounding box (metres) of the sampled viewport edges. */
public data class ProjectedBounds(val minEastingM: Double, val minNorthingM: Double, val maxEastingM: Double, val maxNorthingM: Double) {
    /** Width (easting range), metres. */
    public val widthM: Double get() = maxEastingM - minEastingM

    /** Height (northing range), metres. */
    public val heightM: Double get() = maxNorthingM - minNorthingM
}

/** Why [ProjectedGrid.generate] produced no grid. */
public enum class GridUnsupportedReason {
    /** A viewport coordinate is not finite or out of range (latitude ±90°, longitude ±180°). */
    INVALID_COORDINATES,

    /** The viewport has no area (south ≥ north, or west = east). */
    DEGENERATE_BOUNDS,

    /** West > east: the viewport crosses the antimeridian (not supported; split it in two). */
    ANTIMERIDIAN_CROSSING,

    /** The spacing is not finite and positive. */
    INVALID_SPACING,

    /** The CRS is geographic, not operational, or its method has no inverse in GeoKit. */
    UNSUPPORTED_CRS,

    /**
     * The viewport extends beyond the CRS's area of use by more than the allowed margin, or the projection
     * does not return finite, self-consistent values there.
     */
    OUTSIDE_PROJECTION_DOMAIN,

    /** The projected viewport is wider or taller than the allowed extent. */
    EXTENT_TOO_LARGE,

    /** The spacing needs more lines per axis than allowed (and no coarser nice spacing fits, if requested). */
    TOO_MANY_LINES,
}

/** Result of [ProjectedGrid.generate]. */
public sealed interface GridResult {

    /**
     * A grid in [crs]: constant-easting lines ([eastingLines], west → east) and constant-northing lines
     * ([northingLines], south → north) on multiples of [spacingM], covering [bounds]. [spacingM] differs from
     * [requestedSpacingM] only when the request allowed coarsening. Either list may be empty when the
     * spacing is larger than the viewport.
     */
    public data class Grid(
        val crs: CrsDefinition,
        val requestedSpacingM: Double,
        val spacingM: Double,
        val bounds: ProjectedBounds,
        val eastingLines: List<GridLine>,
        val northingLines: List<GridLine>,
    ) : GridResult {
        /** Number of lines in both directions. */
        public val lineCount: Int get() = eastingLines.size + northingLines.size
    }

    /** No grid: [reason], a short English [detail] for logs, and the CRS if one was resolved. */
    public data class Unsupported(
        val reason: GridUnsupportedReason,
        val detail: String,
        val crs: CrsDefinition? = null,
    ) : GridResult
}

/**
 * Survey grid generation: lines of constant easting and constant northing of one projected CRS, as
 * latitude/longitude polylines for a map. Every line and vertex is computed in that one CRS (no per-point
 * zone or hemisphere choice), so a viewport across a UTM zone boundary or the equator still gets one
 * consistent grid. The projected bounds come from sampling all four viewport edges. Unsupported cases are
 * reported, never approximated with wrong geometry.
 *
 * Projection maths is the CRS's own ([CrsDefinition.projection]; UTM = the cached zone objects [Utm] uses);
 * this class only samples, bounds and steps.
 */
public object ProjectedGrid {

    /** Tolerance of the forward → inverse consistency check on the edge samples, degrees (≈ 1 cm). */
    public const val ROUND_TRIP_TOLERANCE_DEG: Double = 1e-7

    /** Builds the grid for [request], or reports why it cannot. Pure; thread-safe. */
    public fun generate(request: GridRequest): GridResult {
        val v = request.viewport
        val coords = doubleArrayOf(v.southDeg, v.westDeg, v.northDeg, v.eastDeg)
        if (coords.any { !it.isFinite() } || v.southDeg !in -90.0..90.0 || v.northDeg !in -90.0..90.0 ||
            v.westDeg !in -180.0..180.0 || v.eastDeg !in -180.0..180.0
        ) return unsupported(GridUnsupportedReason.INVALID_COORDINATES, "viewport $v is not finite or out of range")
        if (v.westDeg > v.eastDeg) {
            return unsupported(GridUnsupportedReason.ANTIMERIDIAN_CROSSING, "viewport crosses the antimeridian (west ${v.westDeg} > east ${v.eastDeg})")
        }
        if (v.southDeg >= v.northDeg || v.westDeg == v.eastDeg) {
            return unsupported(GridUnsupportedReason.DEGENERATE_BOUNDS, "viewport $v has no area")
        }
        val spacing = request.spacingM
        if (!spacing.isFinite() || spacing <= 0.0) {
            return unsupported(GridUnsupportedReason.INVALID_SPACING, "spacing $spacing m is not finite and positive")
        }

        val crs = resolveCrs(request.crs, v)
        val projection = crs.projection
        if (crs.kind != CrsKind.PROJECTED || !crs.operational || projection == null) {
            return unsupported(GridUnsupportedReason.UNSUPPORTED_CRS, "${crs.id} is not an operational projected CRS", crs)
        }
        if (projection.method == ProjectionMethod.HOTINE_OBLIQUE_MERCATOR_A) {   // ProjectionMethod.inverse has none
            return unsupported(GridUnsupportedReason.UNSUPPORTED_CRS, "${crs.id}: ${projection.method.displayName} has no inverse in GeoKit", crs)
        }

        // Edge samples: in the area of use (with margin), finite and self-consistent.
        val samples = edgeSamples(v, request.edgeSamplesPerSide)
        var minE = Double.POSITIVE_INFINITY; var maxE = Double.NEGATIVE_INFINITY
        var minN = Double.POSITIVE_INFINITY; var maxN = Double.NEGATIVE_INFINITY
        for ((lat, lon) in samples) {
            if (outsideDeg(crs.areaOfUse, lat, lon) > request.domainMarginDeg) {
                return unsupported(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN,
                    "($lat, $lon) is more than ${request.domainMarginDeg}° outside the area of use of ${crs.id}", crs)
            }
            val (e, n) = projection.forward(lat, lon)
            val back = if (e.isFinite() && n.isFinite()) ProjectionMethod.inverse(projection, e, n) else null
            if (back == null || !consistent(lat, lon, back)) {
                return unsupported(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN,
                    "${crs.id} is not finite or not invertible at ($lat, $lon)", crs)
            }
            minE = min(minE, e); maxE = max(maxE, e); minN = min(minN, n); maxN = max(maxN, n)
        }
        val bounds = ProjectedBounds(minE, minN, maxE, maxN)
        if (bounds.widthM > request.maxExtentM || bounds.heightM > request.maxExtentM) {
            return unsupported(GridUnsupportedReason.EXTENT_TOO_LARGE,
                "projected viewport ${bounds.widthM.toLong()} × ${bounds.heightM.toLong()} m exceeds ${request.maxExtentM.toLong()} m", crs)
        }

        // Spacing: the requested one, or the next coarser nice spacing that fits.
        var used = spacing
        while (lineCount(minE, maxE, used) > request.maxLinesPerAxis || lineCount(minN, maxN, used) > request.maxLinesPerAxis) {
            val coarser = if (request.coarsenToFit) GridSpacing.nextCoarser(used) else null
            if (coarser == null) {
                return unsupported(GridUnsupportedReason.TOO_MANY_LINES,
                    "spacing $used m needs ${lineCount(minE, maxE, used)} × ${lineCount(minN, maxN, used)} lines " +
                        "(limit ${request.maxLinesPerAxis} per axis)", crs)
            }
            used = coarser
        }

        val segments = request.segmentsPerLine
        val eastingLines = ArrayList<GridLine>()
        val northingLines = ArrayList<GridLine>()
        val firstE = ceil(minE / used).toLong(); val countE = lineCount(minE, maxE, used)
        for (i in 0 until countE) {
            val e = (firstE + i) * used
            val vertices = line(projection, segments) { t -> e to (minN + (maxN - minN) * t) }
                ?: return unsupported(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN, "${crs.id}: no inverse along easting $e", crs)
            eastingLines.add(GridLine(GridAxis.CONSTANT_EASTING, e, vertices))
        }
        val firstN = ceil(minN / used).toLong(); val countN = lineCount(minN, maxN, used)
        for (i in 0 until countN) {
            val n = (firstN + i) * used
            val vertices = line(projection, segments) { t -> (minE + (maxE - minE) * t) to n }
                ?: return unsupported(GridUnsupportedReason.OUTSIDE_PROJECTION_DOMAIN, "${crs.id}: no inverse along northing $n", crs)
            northingLines.add(GridLine(GridAxis.CONSTANT_NORTHING, n, vertices))
        }
        return GridResult.Grid(crs, spacing, used, bounds, eastingLines, northingLines)
    }

    /** The CRS a [choice] stands for, for viewport [v] (already validated). */
    public fun resolveCrs(choice: GridCrs, v: GeoViewport): CrsDefinition {
        require(v.southDeg in -90.0..90.0 && v.northDeg in -90.0..90.0 &&
            v.westDeg in -180.0..180.0 && v.eastDeg in -180.0..180.0 &&
            v.southDeg < v.northDeg && v.westDeg < v.eastDeg) { "Invalid or unsupported geographic viewport" }
        return when (choice) {
        is GridCrs.ViewportCentreUtm ->
            CrsRegistry.DEFAULT.utm(Utm.zoneFor(v.centreLonDeg), if (v.centreLatDeg >= 0.0) 'N' else 'S')
        is GridCrs.UtmZone -> CrsRegistry.DEFAULT.utm(choice.zone, choice.hemisphere)
        is GridCrs.Projected -> choice.definition
        }
    }

    /** Number of multiples of [spacing] in [lo]..[hi] (0 when none). */
    private fun lineCount(lo: Double, hi: Double, spacing: Double): Long =
        run {
            val first = ceil(lo / spacing)
            val last = floor(hi / spacing)
            // Beyond the exact integer range of Double, neither the index nor adjacent grid lines are reliable.
            if (!first.isFinite() || !last.isFinite() || abs(first) >= 9_007_199_254_740_992.0 ||
                abs(last) >= 9_007_199_254_740_992.0) Long.MAX_VALUE
            else max(0L, last.toLong() - first.toLong() + 1L)
        }

    /** [segments] + 1 inverse-projected vertices of the projected segment [at] (t = 0..1), or null on failure. */
    private inline fun line(projection: SpcsProjection, segments: Int, at: (Double) -> Pair<Double, Double>): List<GridVertex>? {
        val out = ArrayList<GridVertex>(segments + 1)
        for (j in 0..segments) {
            val (e, n) = at(j.toDouble() / segments)
            val (lat, lon) = ProjectionMethod.inverse(projection, e, n) ?: return null
            if (!lat.isFinite() || !lon.isFinite()) return null
            out.add(GridVertex(lat, lon))
        }
        return out
    }

    /** Points along the four edges of [v], [perSide] per edge including the corners. */
    private fun edgeSamples(v: GeoViewport, perSide: Int): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>(4 * perSide)
        for (i in 0 until perSide) {
            val t = i.toDouble() / (perSide - 1)
            val lat = v.southDeg + (v.northDeg - v.southDeg) * t
            val lon = v.westDeg + (v.eastDeg - v.westDeg) * t
            out.add(v.southDeg to lon); out.add(v.northDeg to lon)
            out.add(lat to v.westDeg); out.add(lat to v.eastDeg)
        }
        return out
    }

    /** How far (degrees, the larger of latitude and longitude excess) a point lies outside [a]; 0 inside. */
    private fun outsideDeg(a: AreaOfUse, latDeg: Double, lonDeg: Double): Double {
        val latOut = max(0.0, max(a.south - latDeg, latDeg - a.north))
        val lonOut = if (a.east - a.west >= 360.0) 0.0 else {
            val width = ((a.east - a.west) % 360.0 + 360.0) % 360.0
            val offset = ((lonDeg - a.west) % 360.0 + 360.0) % 360.0
            if (offset <= width) 0.0 else min(offset - width, 360.0 - offset)
        }
        return max(latOut, lonOut)
    }

    private fun consistent(lat: Double, lon: Double, back: Pair<Double, Double>): Boolean {
        val dLat = abs(back.first - lat)
        val dLonRaw = abs(back.second - lon) % 360.0
        val dLon = min(dLonRaw, 360.0 - dLonRaw)
        return back.first.isFinite() && back.second.isFinite() &&
            dLat <= ROUND_TRIP_TOLERANCE_DEG && dLon <= ROUND_TRIP_TOLERANCE_DEG
    }

    private fun unsupported(reason: GridUnsupportedReason, detail: String, crs: CrsDefinition? = null): GridResult =
        GridResult.Unsupported(reason, detail, crs)
}
