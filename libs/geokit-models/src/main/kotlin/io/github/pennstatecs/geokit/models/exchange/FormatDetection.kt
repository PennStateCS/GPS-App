package io.github.pennstatecs.geokit.models.exchange

/** Formats [FormatDetection] can recognise. Recognition is not support: only some have readers in this library. */
public enum class DetectedFormat(public val readable: Boolean) {
    GLB(true), GLTF_JSON(false), BINARY_STL(true), ASCII_STL(false), OBJ(true), LANDXML(true), GEOJSON(true),
    PLY(false), IFC_STEP(false), E57(false), LAS(false), LAZ(false), UNKNOWN(false),
}

public enum class DetectionConfidence {
    /** A format signature (magic bytes or a declared root) matched and its internal consistency check passed. */
    CERTAIN,
    /** Structural cues matched (e.g. OBJ statements), but there is no signature. */
    PROBABLE,
    NONE,
}

/** Result of [FormatDetection.detect]. [extensionMismatch] is true when a file name was given and its extension names a different format. */
public class FormatDetectionResult internal constructor(
    public val format: DetectedFormat,
    public val confidence: DetectionConfidence,
    public val reason: String,
    public val extensionMismatch: Boolean,
)

/**
 * Identifies an exchange file from its first bytes, never from its name alone (names are checked only to warn). Reads
 * at most [FormatDetection.SNIFF_BYTES] bytes of the head, plus the total length (needed for binary STL), allocates
 * nothing proportional to the file and parses nothing fully. Binary checks come first, because a binary STL header is
 * free text and may begin with "solid".
 */
public object FormatDetection {
    public const val SNIFF_BYTES: Int = 4096

    /** [head] is the first bytes of the file (at least min(length, [SNIFF_BYTES]) of them when available); [totalLength] its size. */
    public fun detect(head: ByteArray, totalLength: Long, fileName: String? = null): FormatDetectionResult {
        require(totalLength >= head.size) { "Total length is shorter than the head" }
        val (f, c, why) = sniff(head, totalLength)
        val ext = fileName?.substringAfterLast('.', "")?.lowercase()
        val expected = when (ext) {
            "glb" -> setOf(DetectedFormat.GLB); "gltf" -> setOf(DetectedFormat.GLTF_JSON)
            "stl" -> setOf(DetectedFormat.BINARY_STL, DetectedFormat.ASCII_STL); "obj" -> setOf(DetectedFormat.OBJ)
            "xml", "landxml" -> setOf(DetectedFormat.LANDXML); "geojson", "json" -> setOf(DetectedFormat.GEOJSON, DetectedFormat.GLTF_JSON)
            "ply" -> setOf(DetectedFormat.PLY); "ifc" -> setOf(DetectedFormat.IFC_STEP); "e57" -> setOf(DetectedFormat.E57)
            "las" -> setOf(DetectedFormat.LAS); "laz" -> setOf(DetectedFormat.LAZ)
            else -> null
        }
        return FormatDetectionResult(f, c, why, expected != null && f != DetectedFormat.UNKNOWN && f !in expected)
    }

    private fun le32(b: ByteArray, o: Int): Long = (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
        ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun startsWith(b: ByteArray, s: String): Boolean = b.size >= s.length && s.indices.all { b[it] == s[it].code.toByte() }

    private fun sniff(b: ByteArray, len: Long): Triple<DetectedFormat, DetectionConfidence, String> {
        if (startsWith(b, "glTF") && b.size >= 12) {
            val declared = le32(b, 8)
            return if (le32(b, 4) == 2L && declared == len) Triple(DetectedFormat.GLB, DetectionConfidence.CERTAIN, "glTF magic, version 2, declared length matches")
            else Triple(DetectedFormat.GLB, DetectionConfidence.PROBABLE, "glTF magic but version ${le32(b, 4)} or declared length $declared ≠ $len")
        }
        if (startsWith(b, "ASTM-E57")) return Triple(DetectedFormat.E57, DetectionConfidence.CERTAIN, "ASTM-E57 signature")
        if (startsWith(b, "LASF") && b.size >= 105) {
            // Point data format id at byte 104; bit 7 set is the LAZ convention.
            val compressed = (b[104].toInt() and 0x80) != 0
            return Triple(if (compressed) DetectedFormat.LAZ else DetectedFormat.LAS, DetectionConfidence.CERTAIN, "LASF signature" + if (compressed) ", compressed point format" else "")
        }
        if (startsWith(b, "ply\n") || startsWith(b, "ply\r\n")) return Triple(DetectedFormat.PLY, DetectionConfidence.CERTAIN, "ply header")
        // Binary STL: 80-byte header, uint32 count, 50 bytes per triangle. Exact length is the decisive test.
        if (len >= 84 && b.size >= 84 && 84 + 50 * le32(b, 80) == len)
            return Triple(DetectedFormat.BINARY_STL, DetectionConfidence.CERTAIN, "length equals 84 + 50 × declared triangle count")

        val text = decodeHead(b) ?: return Triple(DetectedFormat.UNKNOWN, DetectionConfidence.NONE, "binary content with no known signature")
        val t = text.trimStart('﻿', ' ', '\t', '\r', '\n')
        if (t.startsWith("ISO-10303-21;")) {
            val ifc = Regex("""FILE_SCHEMA\s*\(\s*\(\s*'IFC""", RegexOption.IGNORE_CASE).containsMatchIn(t)
            return Triple(if (ifc) DetectedFormat.IFC_STEP else DetectedFormat.UNKNOWN, if (ifc) DetectionConfidence.CERTAIN else DetectionConfidence.NONE,
                if (ifc) "STEP header with an IFC schema" else "STEP file with a non-IFC (or unseen) schema")
        }
        if (t.startsWith("<")) {
            val root = Regex("""<(?![?!])([A-Za-z_][\w.\-]*:)?([A-Za-z_][\w.\-]*)""").find(t.replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), ""))
            return if (root?.groupValues?.get(2) == "LandXML") Triple(DetectedFormat.LANDXML, DetectionConfidence.CERTAIN, "XML root element LandXML")
            else Triple(DetectedFormat.UNKNOWN, DetectionConfidence.NONE, "XML with root ${root?.groupValues?.get(2)}")
        }
        if (t.startsWith("{")) {
            if (Regex(""""asset"\s*:\s*\{""").containsMatchIn(t) && Regex(""""version"\s*:\s*"2""").containsMatchIn(t))
                return Triple(DetectedFormat.GLTF_JSON, DetectionConfidence.PROBABLE, "JSON with a glTF asset version 2 member")
            val type = Regex(""""type"\s*:\s*"(\w+)"""").find(t)?.groupValues?.get(1)
            val geo = setOf("FeatureCollection", "Feature", "Point", "MultiPoint", "LineString", "MultiLineString", "Polygon", "MultiPolygon", "GeometryCollection")
            return if (type in geo) Triple(DetectedFormat.GEOJSON, DetectionConfidence.PROBABLE, "JSON with GeoJSON type $type")
            else Triple(DetectedFormat.UNKNOWN, DetectionConfidence.NONE, "JSON of unknown kind")
        }
        if (Regex("""^solid\b""").containsMatchIn(t) && Regex("""\bfacet\s+normal\b""").containsMatchIn(t))
            return Triple(DetectedFormat.ASCII_STL, DetectionConfidence.CERTAIN, "solid … facet normal")
        val lines = t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(200).toList()
        val obj = lines.count { Regex("""^(v|vn|vt|f|o|g|usemtl|mtllib|s|l)\s""").containsMatchIn(it) }
        if (lines.isNotEmpty() && obj >= maxOf(1, (lines.size * 0.8).toInt()) && lines.any { it.startsWith("v ") })
            return Triple(DetectedFormat.OBJ, DetectionConfidence.PROBABLE, "$obj of ${lines.size} lines are OBJ statements")
        return Triple(DetectedFormat.UNKNOWN, DetectionConfidence.NONE, "text with no recognised structure")
    }

    /** The head as text if it is plausibly UTF-8 text (no NUL, few control characters); the last bytes may be a cut sequence. */
    private fun decodeHead(b: ByteArray): String? {
        val n = minOf(b.size, SNIFF_BYTES)
        var control = 0
        for (i in 0 until n) { val c = b[i].toInt() and 0xFF; if (c == 0) return null; if (c < 9 || (c in 14..31)) control++ }
        if (control > n / 100 + 1) return null
        return String(b, 0, n, Charsets.UTF_8)
    }
}
