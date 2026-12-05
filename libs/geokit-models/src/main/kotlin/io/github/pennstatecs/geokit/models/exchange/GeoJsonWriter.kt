package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import java.math.BigDecimal
import java.math.RoundingMode

/** Options for [GeoJsonWriter]. */
public class GeoJsonWriteOptions(
    /**
     * Decimal places for longitude and latitude. RFC 7946 suggests 6 (≈ 0.1 m); survey data needs more: 8 ≈ 1 mm,
     * 9 ≈ 0.1 mm at the equator. Heights use [heightDecimals].
     */
    public val coordinateDecimals: Int = 9,
    public val heightDecimals: Int = 4,
    /** Reverse rings that break the right-hand rule (exterior counter-clockwise, holes clockwise), as RFC 7946 asks writers to. */
    public val enforceRightHandRule: Boolean = true,
    /** Write a computed `bbox` on the collection. */
    public val writeBbox: Boolean = false,
) {
    init { require(coordinateDecimals in 0..15 && heightDecimals in 0..15) { "Decimals must be in 0..15" } }
}

/**
 * RFC 7946 FeatureCollection writer. Output is compact, member order fixed (type, id, bbox, geometry, properties, then
 * foreign members), numbers in plain decimal notation rounded half-even, so equal input gives byte-identical output.
 * Properties and foreign members are re-serialised from their parsed JSON (and so validated). Segments crossing the
 * antimeridian are written as given, not split; GeoJSON readers may draw them the long way round.
 *
 * Rounding is checked, not trusted: winding is decided on the ROUNDED coordinates, and a LineString whose positions
 * round to fewer than two distinct points, or a ring that rounds to fewer than three distinct points or to zero area,
 * is refused with [IllegalArgumentException] rather than written degenerate. Use more [GeoJsonWriteOptions.coordinateDecimals].
 *
 * The collection `bbox` ([GeoJsonWriteOptions.writeBbox]) is the smallest longitude interval holding every position: when
 * that interval crosses the antimeridian, west > east, as RFC 7946 §5.2 specifies.
 */
public object GeoJsonWriter {
    public fun write(features: List<GeoJsonFeature>, options: GeoJsonWriteOptions = GeoJsonWriteOptions(), foreignMembersJson: String? = null): String {
        val sb = StringBuilder("{\"type\":\"FeatureCollection\"")
        if (options.writeBbox) bbox(features)?.let { b -> sb.append(",\"bbox\":[").append(b.joinToString(",") { num(it, options.coordinateDecimals) }).append(']') }
        sb.append(",\"features\":[")
        features.forEachIndexed { i, f -> if (i > 0) sb.append(','); feature(sb, f, options) }
        sb.append(']')
        foreign(sb, foreignMembersJson, setOf("type", "features", "bbox"))
        return sb.append('}').toString()
    }

    public fun write(document: GeoJsonDocument, options: GeoJsonWriteOptions = GeoJsonWriteOptions()): String =
        write(document.features, options, document.foreignMembersJson)

    private fun feature(sb: StringBuilder, f: GeoJsonFeature, o: GeoJsonWriteOptions) {
        sb.append("{\"type\":\"Feature\"")
        f.id?.let { id -> sb.append(",\"id\":"); if (f.idIsNumber) sb.append(BigDecimal(id).toPlainString()) else sb.append(org.json.JSONObject.quote(id)) }
        f.bbox()?.let { b -> sb.append(",\"bbox\":[").append(b.joinToString(",") { num(it, o.coordinateDecimals) }).append(']') }
        sb.append(",\"geometry\":"); if (f.geometry == null) sb.append("null") else geometry(sb, f.geometry, o)
        sb.append(",\"properties\":")
        if (f.propertiesJson == null) sb.append("null") else sb.append(BoundedJson.parseObject(f.propertiesJson, GeoJson.DEFAULT_MAX_CHARS).toString())
        foreign(sb, f.foreignMembersJson, setOf("type", "id", "bbox", "geometry", "properties"))
        sb.append('}')
    }

    private fun foreign(sb: StringBuilder, json: String?, reserved: Set<String>) {
        if (json == null) return
        val o = BoundedJson.parseObject(json, GeoJson.DEFAULT_MAX_CHARS)
        val keys = (o.keys() as Iterator<*>).asSequence().map { it as String }.toList().sorted()
        for (k in keys) {
            require(k !in reserved) { "Foreign member \"$k\" would replace a GeoJSON member" }
            // A one-member object serialises the key and value with the library's own escaping; drop its braces.
            val one = org.json.JSONObject().put(k, o.get(k) as Any).toString()
            sb.append(',').append(one, 1, one.length - 1)
        }
    }

    private fun geometry(sb: StringBuilder, g: GeoJsonGeometry, o: GeoJsonWriteOptions) {
        fun r(p: GeoJsonPosition) = GeoJsonPosition(num(p.lonDeg, o.coordinateDecimals).toDouble(), num(p.latDeg, o.coordinateDecimals).toDouble(), p.heightM)
        fun distinct(ps: List<GeoJsonPosition>) = ps.map { r(it).let { q -> q.lonDeg to q.latDeg } }.toSet().size
        fun pos(p: GeoJsonPosition) {
            sb.append('[').append(num(p.lonDeg, o.coordinateDecimals)).append(',').append(num(p.latDeg, o.coordinateDecimals))
            p.heightM?.let { sb.append(',').append(num(it, o.heightDecimals)) }
            sb.append(']')
        }
        fun line(ps: List<GeoJsonPosition>) { sb.append('['); ps.forEachIndexed { i, p -> if (i > 0) sb.append(','); pos(p) }; sb.append(']') }
        fun lineString(ps: List<GeoJsonPosition>) {
            require(distinct(ps) >= 2) { "LineString collapses to one point at ${o.coordinateDecimals} decimals" }
            line(ps)
        }
        fun rings(rs: List<List<GeoJsonPosition>>) {
            sb.append('[')
            rs.forEachIndexed { k, ring ->
                if (k > 0) sb.append(',')
                val area = signedArea(ring.map(::r))
                require(distinct(ring) >= 3 && area != 0.0) { "Polygon ring ${k} collapses (zero area) at ${o.coordinateDecimals} decimals" }
                line(if (o.enforceRightHandRule && ((k == 0) != (area > 0))) ring.reversed() else ring)
            }
            sb.append(']')
        }
        when (g) {
            is GeoJsonGeometry.Point -> { sb.append("{\"type\":\"Point\",\"coordinates\":"); pos(g.position) }
            is GeoJsonGeometry.MultiPoint -> { sb.append("{\"type\":\"MultiPoint\",\"coordinates\":"); line(g.positions) }
            is GeoJsonGeometry.LineString -> { sb.append("{\"type\":\"LineString\",\"coordinates\":"); lineString(g.positions) }
            is GeoJsonGeometry.MultiLineString -> { sb.append("{\"type\":\"MultiLineString\",\"coordinates\":["); g.lines.forEachIndexed { i, l -> if (i > 0) sb.append(','); lineString(l) }; sb.append(']') }
            is GeoJsonGeometry.Polygon -> { sb.append("{\"type\":\"Polygon\",\"coordinates\":"); rings(g.rings) }
            is GeoJsonGeometry.MultiPolygon -> { sb.append("{\"type\":\"MultiPolygon\",\"coordinates\":["); g.polygons.forEachIndexed { i, p -> if (i > 0) sb.append(','); rings(p) }; sb.append(']') }
            is GeoJsonGeometry.GeometryCollection -> {
                sb.append("{\"type\":\"GeometryCollection\",\"geometries\":["); g.geometries.forEachIndexed { i, c -> if (i > 0) sb.append(','); geometry(sb, c, o) }; sb.append("]}"); return
            }
        }
        sb.append('}')
    }

    private fun signedArea(r: List<GeoJsonPosition>): Double {
        val f = r.first(); var a = 0.0
        for (i in 0 until r.size - 1) a += (r[i].lonDeg - f.lonDeg) * (r[i + 1].latDeg - f.latDeg) - (r[i + 1].lonDeg - f.lonDeg) * (r[i].latDeg - f.latDeg)
        return a
    }

    internal fun num(v: Double, decimals: Int): String {
        val s = BigDecimal(v).setScale(decimals, RoundingMode.HALF_EVEN).stripTrailingZeros()
        return if (s.signum() == 0) "0" else s.toPlainString()
    }

    /**
     * [west, south, east, north] (and heights when every position has one); null if empty. Longitudes: the complement of
     * the largest gap between sorted longitudes, the wrap-around gap included, so a set straddling ±180° gives west > east.
     */
    private fun bbox(features: List<GeoJsonFeature>): DoubleArray? {
        val ps = ArrayList<GeoJsonPosition>()
        fun collect(g: GeoJsonGeometry) {
            when (g) {
                is GeoJsonGeometry.Point -> ps += g.position
                is GeoJsonGeometry.MultiPoint -> ps += g.positions
                is GeoJsonGeometry.LineString -> ps += g.positions
                is GeoJsonGeometry.MultiLineString -> g.lines.forEach { ps += it }
                is GeoJsonGeometry.Polygon -> g.rings.forEach { ps += it }
                is GeoJsonGeometry.MultiPolygon -> g.polygons.forEach { p -> p.forEach { ps += it } }
                is GeoJsonGeometry.GeometryCollection -> g.geometries.forEach(::collect)
            }
        }
        features.forEach { it.geometry?.let(::collect) }
        if (ps.isEmpty()) return null
        val withH = ps.all { it.heightM != null }
        val (west, east) = longitudeInterval(ps.map { it.lonDeg })
        return if (withH) doubleArrayOf(west, ps.minOf { it.latDeg }, ps.minOf { it.heightM!! }, east, ps.maxOf { it.latDeg }, ps.maxOf { it.heightM!! })
        else doubleArrayOf(west, ps.minOf { it.latDeg }, east, ps.maxOf { it.latDeg })
    }

    /** Smallest arc of longitudes holding all of [lons]: (west, east), west > east when it crosses ±180°. */
    internal fun longitudeInterval(lons: List<Double>): Pair<Double, Double> {
        val l = lons.map { if (it == 180.0) -180.0 else it }.distinct().sorted()
        if (l.size == 1) return lons.first() to lons.first()
        var gap = l.first() + 360.0 - l.last(); var west = l.first(); var east = l.last()   // wrap-around gap: no crossing
        for (i in 1 until l.size) {
            val g = l[i] - l[i - 1]
            if (g > gap) { gap = g; west = l[i]; east = l[i - 1] }
        }
        return west to east
    }
}
