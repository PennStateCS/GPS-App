package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.json.JSONArray
import org.json.JSONObject

/** An RFC 7946 position: WGS 84 longitude and latitude in degrees, optional height in metres above the ellipsoid. */
public class GeoJsonPosition internal constructor(public val lonDeg: Double, public val latDeg: Double, public val heightM: Double?)

/** RFC 7946 geometries. Coordinates are as read; ring closure and ranges were validated. */
public sealed class GeoJsonGeometry {
    public class Point internal constructor(public val position: GeoJsonPosition) : GeoJsonGeometry()
    public class MultiPoint internal constructor(public val positions: List<GeoJsonPosition>) : GeoJsonGeometry()
    public class LineString internal constructor(public val positions: List<GeoJsonPosition>) : GeoJsonGeometry()
    public class MultiLineString internal constructor(public val lines: List<List<GeoJsonPosition>>) : GeoJsonGeometry()
    /** Rings[0] is the exterior; later rings are holes. Each ring is closed (first position repeated last). */
    public class Polygon internal constructor(public val rings: List<List<GeoJsonPosition>>) : GeoJsonGeometry()
    public class MultiPolygon internal constructor(public val polygons: List<List<List<GeoJsonPosition>>>) : GeoJsonGeometry()
    public class GeometryCollection internal constructor(public val geometries: List<GeoJsonGeometry>) : GeoJsonGeometry()
}

/** A feature. [id] is the string or number id as text; [propertiesJson] is the properties object as JSON text, or null. */
public class GeoJsonFeature internal constructor(public val id: String?, public val geometry: GeoJsonGeometry?, public val propertiesJson: String?)

public class GeoJsonDocument internal constructor(features: List<GeoJsonFeature>, warnings: List<String>) {
    public val features: List<GeoJsonFeature> = java.util.Collections.unmodifiableList(ArrayList(features))
    /** Deviations that RFC 7946 says a reader should not reject (winding, extra position members, legacy crs). */
    public val warnings: List<String> = java.util.Collections.unmodifiableList(ArrayList(warnings))
}

/**
 * GeoJSON (RFC 7946) reader for untrusted text, built on [BoundedJson] (strict JSON, bounded size and nesting, no
 * duplicate member names).
 *
 * A root Feature, FeatureCollection or bare geometry is accepted. Rejected: positions with fewer than two numbers or
 * non-finite values; longitude outside [−180, 180] or latitude outside [−90, 90] (usually projected coordinates written
 * as GeoJSON, which RFC 7946 does not allow); LineStrings with fewer than two positions; rings with fewer than four
 * positions or not closed; a legacy `crs` member naming anything other than OGC CRS84. Warned, not rejected: rings not
 * following the right-hand rule, positions with more than three members (the extra members are dropped), a CRS84 `crs`
 * member, and line segments spanning more than 180° of longitude (which RFC 7946 says should be split at the
 * antimeridian). Heights are ellipsoidal per RFC 7946; the reader cannot verify what a producer actually wrote.
 */
public object GeoJson {
    public const val DEFAULT_MAX_CHARS: Int = 32 * 1024 * 1024
    private val CRS84 = setOf("urn:ogc:def:crs:OGC:1.3:CRS84", "urn:ogc:def:crs:OGC::CRS84", "http://www.opengis.net/def/crs/OGC/1.3/CRS84")

    public fun read(text: String, maxChars: Int = DEFAULT_MAX_CHARS): GeoJsonDocument {
        val root = BoundedJson.parseObject(text, maxChars)
        val warnings = ArrayList<String>()
        crs(root, warnings)
        val features = when (val type = root.optString("type", "")) {
            "FeatureCollection" -> {
                val arr = root.optJSONArray("features") ?: throw IllegalArgumentException("FeatureCollection without a features array")
                (0 until arr.length()).map { feature(arr.optJSONObject(it) ?: throw IllegalArgumentException("features[$it] is not an object"), "features[$it]", warnings) }
            }
            "Feature" -> listOf(feature(root, "root", warnings))
            "" -> throw IllegalArgumentException("Missing type")
            else -> listOf(GeoJsonFeature(null, geometry(root, "root", warnings), null)).also { require(type in GEOMETRY_TYPES) { "Unknown type $type" } }
        }
        return GeoJsonDocument(features, warnings)
    }

    private val GEOMETRY_TYPES = setOf("Point", "MultiPoint", "LineString", "MultiLineString", "Polygon", "MultiPolygon", "GeometryCollection")

    private fun crs(o: JSONObject, warnings: MutableList<String>) {
        val crs = o.opt("crs") ?: return
        if (crs == JSONObject.NULL) return
        val name = (crs as? JSONObject)?.optJSONObject("properties")?.optString("name", "")
        require(name != null && name in CRS84) { "Legacy crs member \"$name\" is not CRS84; RFC 7946 coordinates must be WGS 84 longitude/latitude" }
        warnings.add("Legacy crs member (CRS84) ignored")
    }

    private fun feature(o: JSONObject, where: String, warnings: MutableList<String>): GeoJsonFeature {
        require(o.optString("type") == "Feature") { "$where is not a Feature" }
        crs(o, warnings)
        val id = when (val v = o.opt("id")) { null, JSONObject.NULL -> null; is String -> v; is Number -> v.toString(); else -> throw IllegalArgumentException("$where id must be a string or number") }
        val g = o.opt("geometry")
        val geometry = when (g) { null -> throw IllegalArgumentException("$where has no geometry member"); JSONObject.NULL -> null; is JSONObject -> geometry(g, "$where.geometry", warnings); else -> throw IllegalArgumentException("$where geometry is not an object") }
        val props = when (val p = o.opt("properties")) { null, JSONObject.NULL -> null; is JSONObject -> p.toString(); else -> throw IllegalArgumentException("$where properties must be an object or null") }
        return GeoJsonFeature(id, geometry, props)
    }

    private fun geometry(o: JSONObject, where: String, w: MutableList<String>): GeoJsonGeometry {
        val type = o.optString("type", "")
        if (type == "GeometryCollection") {
            val arr = o.optJSONArray("geometries") ?: throw IllegalArgumentException("$where has no geometries array")
            return GeoJsonGeometry.GeometryCollection((0 until arr.length()).map { geometry(arr.optJSONObject(it) ?: throw IllegalArgumentException("$where.geometries[$it] is not an object"), "$where.geometries[$it]", w) })
        }
        val c = o.optJSONArray("coordinates") ?: throw IllegalArgumentException("$where ($type) has no coordinates array")
        return when (type) {
            "Point" -> GeoJsonGeometry.Point(position(c, where, w))
            "MultiPoint" -> GeoJsonGeometry.MultiPoint(list(c, where) { a, p -> position(a, p, w) })
            "LineString" -> GeoJsonGeometry.LineString(line(c, where, w))
            "MultiLineString" -> GeoJsonGeometry.MultiLineString(list(c, where) { a, p -> line(a, p, w) })
            "Polygon" -> GeoJsonGeometry.Polygon(polygon(c, where, w))
            "MultiPolygon" -> GeoJsonGeometry.MultiPolygon(list(c, where) { a, p -> polygon(a, p, w) })
            else -> throw IllegalArgumentException("$where has unknown geometry type \"$type\"")
        }
    }

    private fun <T> list(a: JSONArray, where: String, f: (JSONArray, String) -> T): List<T> =
        (0 until a.length()).map { f(a.optJSONArray(it) ?: throw IllegalArgumentException("$where[$it] is not an array"), "$where[$it]") }

    private fun position(a: JSONArray, where: String, w: MutableList<String>): GeoJsonPosition {
        require(a.length() >= 2) { "$where: a position needs at least two numbers" }
        val v = DoubleArray(minOf(a.length(), 3)) { k ->
            val x = a.opt(k); require(x is Number) { "$where[$k] is not a number" }
            x.toDouble().also { require(it.isFinite()) { "$where[$k] is not finite" } }
        }
        if (a.length() > 3) w.add("$where: position members beyond the third dropped")
        require(v[0] in -180.0..180.0 && v[1] in -90.0..90.0) { "$where: (${v[0]}, ${v[1]}) is not WGS 84 longitude/latitude" }
        return GeoJsonPosition(v[0], v[1], v.getOrNull(2))
    }

    private fun line(a: JSONArray, where: String, w: MutableList<String>): List<GeoJsonPosition> {
        val p = list(a, where) { x, q -> position(x, q, w) }
        require(p.size >= 2) { "$where: a LineString needs at least two positions" }
        for (i in 1 until p.size) if (kotlin.math.abs(p[i].lonDeg - p[i - 1].lonDeg) > 180) { w.add("$where: segment $i spans more than 180° of longitude (antimeridian not split)"); break }
        return p
    }

    private fun polygon(a: JSONArray, where: String, w: MutableList<String>): List<List<GeoJsonPosition>> {
        val rings = list(a, where) { x, q -> line(x, q, w) }
        require(rings.isNotEmpty()) { "$where: a Polygon needs an exterior ring" }
        rings.forEachIndexed { k, r ->
            require(r.size >= 4) { "$where[$k]: a ring needs at least four positions" }
            val f = r.first(); val l = r.last()
            require(f.lonDeg == l.lonDeg && f.latDeg == l.latDeg && f.heightM == l.heightM) { "$where[$k]: ring is not closed" }
            // Right-hand rule: exterior counter-clockwise (positive planar area in lon/lat), holes clockwise.
            var area2 = 0.0
            for (i in 0 until r.size - 1) area2 += (r[i].lonDeg - f.lonDeg) * (r[i + 1].latDeg - f.latDeg) - (r[i + 1].lonDeg - f.lonDeg) * (r[i].latDeg - f.latDeg)
            if ((k == 0 && area2 < 0) || (k > 0 && area2 > 0)) w.add("$where[$k]: ring does not follow the right-hand rule")
        }
        return rings
    }
}
