package io.github.pennstatecs.geokit.exchange

/** Small OGC-style WKT point codec: POINT (x y) and POINT Z (x y z).
 * No CRS, SRID, M ordinate, EMPTY, or other geometry types are inferred or supported.
 */
public object PointWkt {
    private const val NUMBER = "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?"
    private val pattern = Regex("^\\s*POINT\\s*(Z\\s*)?\\(\\s*($NUMBER)\\s+($NUMBER)(?:\\s+($NUMBER))?\\s*\\)\\s*$", RegexOption.IGNORE_CASE)

    public fun encode(point: ExchangePoint): String =
        if(point.z==null) "POINT (${point.x} ${point.y})" else "POINT Z (${point.x} ${point.y} ${point.z})"

    /** WKT carries geometry only; the caller supplies an identifier. */
    public fun decode(wkt: String,id: String): ExchangePoint {
        val m=requireNotNull(pattern.matchEntire(wkt)){"Unsupported or malformed point WKT"}
        val z=m.groupValues[4]
        require(m.groupValues[1].isNotEmpty()==z.isNotEmpty()){"Explicit Z dimensionality must match coordinates"}
        return ExchangePoint(id,m.groupValues[2].toDouble(),m.groupValues[3].toDouble(),z.takeIf{it.isNotEmpty()}?.toDouble())
    }
}

/** RFC 7946 point FeatureCollection writer, without a JSON dependency.
 * Input MUST already be WGS84 longitude/latitude in degrees and optional ellipsoidal height
 * in metres. No projected, orthometric or arbitrary datum coordinates may be passed as GeoJSON.
 * This is a writer only, not a general GeoJSON parser.
 */
public object GeoJsonPoints {
    public fun encodeWgs84(points: List<ExchangePoint>): String = buildString {
        append("{\"type\":\"FeatureCollection\",\"features\":[")
        points.forEachIndexed { i,p ->
            require(p.x in -180.0..180.0 && p.y in -90.0..90.0){"Expected longitude/latitude degrees"}
            if(i>0)append(',')
            append("{\"type\":\"Feature\",\"id\":")
            append(json(p.id))
            append(",\"geometry\":{\"type\":\"Point\",\"coordinates\":[")
            append(p.x);append(',');append(p.y)
            if(p.z!=null){append(',');append(p.z)}
            append("]},\"properties\":{\"description\":")
            append(json(p.description));append("}}")
        }
        append("]}")
    }
    private fun json(s:String):String=buildString{
        append('"')
        for(c in s)when(c){
            '"'->append("\\\"")
            '\\'->append("\\\\")
            else->if(c.code<32||c.isSurrogate())append("\\u"+c.code.toString(16).padStart(4,'0')) else append(c)
        }
        append('"')
    }
}
