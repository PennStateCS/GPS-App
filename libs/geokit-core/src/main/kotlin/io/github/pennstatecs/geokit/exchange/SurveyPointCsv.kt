package io.github.pennstatecs.geokit.exchange

/** A named point in one caller-selected Cartesian or geographic CRS.
 * x/y axis order is explicit: easting/northing for projected data, longitude/latitude for geographic data.
 * The optional z uses the caller's declared vertical reference. No CRS or datum conversion is implied.
 */
public class ExchangePoint(public val id: String, public val x: Double, public val y: Double,
    public val z: Double?, public val description: String = "") {
    init { require(id.isNotBlank() && x.isFinite() && y.isFinite() && (z == null || z.isFinite())) }
}

/** Fixed-header UTF-8-compatible CSV point exchange: id,x,y,z,description.
 * Coordinates use plain decimal notation (never exponent notation), decimal dots, no grouping, and caller-defined
 * CRS/units; the shortest text that round-trips the Double is written. Empty z means unknown.
 * Fully empty lines (e.g. a trailing blank line) are ignored on decode.
 * Quoting follows conventional CSV double-quote escaping, including embedded CR/LF.
 * This is not an importer for arbitrary vendor CSV or SurReal AR backup files.
 */
public object SurveyPointCsv {
    public fun encode(points: List<ExchangePoint>): String = buildString {
        append("id,x,y,z,description\r\n")
        for (p in points) {
            append(listOf(p.id,plain(p.x),plain(p.y),p.z?.let(::plain) ?: "",p.description)
                .joinToString(",") { quoteField(it) })
            append("\r\n")
        }
    }

    /** Strict schema; malformed rows fail rather than shifting columns or guessing axis order.
     * Input is already in memory. Caller supplies a bounded file/stream before decoding.
     */
    public fun decode(csv: String): List<ExchangePoint> {
        val rows = parse(csv.removePrefix("\uFEFF"))
        require(rows.isNotEmpty() && rows.first() == listOf("id","x","y","z","description")) { "Unexpected CSV header" }
        return rows.drop(1).withIndex().filter { (_, r) -> r != BLANK_ROW }.map { (i, r) ->
            require(r.size == 5) { "Expected five columns in record ${i+2}" }
            fun number(s: String): Double = requireNotNull(s.takeIf { NUMBER.matches(it) }?.toDoubleOrNull()?.takeIf { it.isFinite() }) {
                "Invalid coordinate in record ${i+2}"
            }
            ExchangePoint(r[0],number(r[1]),number(r[2]),if(r[3].isEmpty())null else number(r[3]),r[4])
        }
    }

    private val BLANK_ROW = listOf("")
    /** Optional sign, digits with an optional fraction (or a leading-dot fraction), optional exponent; nothing else. */
    private val NUMBER = Regex("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?")

    /** Shortest round-trip digits (as Double.toString) without an exponent; -0.0 is written as 0.0. */
    private fun plain(v: Double): String =
        java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString().let { if ('.' in it) it else "$it.0" }

    /** Encode one literal CSV field; spreadsheet-specific policies remain the caller's responsibility. */
    public fun quoteField(s: String): String =
        if(s.any{it==','||it=='"'||it=='\r'||it=='\n'}) "\"" + s.replace("\"","\"\"") + "\"" else s

    private fun parse(s: String): List<List<String>> {
        val rows=ArrayList<List<String>>(); val row=ArrayList<String>(); val field=StringBuilder()
        var quoted=false; var closed=false; var i=0; var started=false
        fun finishField(){row.add(field.toString());field.setLength(0);closed=false;started=false}
        fun finishRow(){finishField();rows.add(ArrayList(row));row.clear()}
        while(i<s.length){
            val c=s[i++]
            if(quoted){
                if(c=='"'){
                    if(i<s.length&&s[i]=='"'){field.append('"');i++}
                    else{quoted=false;closed=true}
                }else field.append(c)
            }else{
                when(c){
                    ','->finishField()
                    '\r','\n'->{if(c=='\r'&&i<s.length&&s[i]=='\n')i++;finishRow()}
                    '"'->{require(!started&&!closed){"Unexpected quote"};quoted=true;started=true}
                    else->{require(!closed){"Unexpected character after closing quote"};field.append(c);started=true}
                }
            }
        }
        require(!quoted){"Unterminated quoted field"}
        if(started||closed||row.isNotEmpty())finishRow()
        return rows
    }
}
