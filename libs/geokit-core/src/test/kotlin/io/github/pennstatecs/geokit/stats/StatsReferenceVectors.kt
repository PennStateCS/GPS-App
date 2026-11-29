package io.github.pennstatecs.geokit.stats

import kotlin.math.abs
import kotlin.math.max

/**
 * Reads the NumPy / SciPy reference vectors in `src/test/resources/stats/` written by
 * `libs/geokit-core/tools/stats/gen_stats_vectors.py` (format documented there).
 */
internal class RefCase(val name: String, private val fields: Map<String, List<String>>) {
    val rejects: Boolean get() = fields["expect"]?.firstOrNull() == "reject"
    fun has(key: String): Boolean = key in fields
    fun d(key: String): DoubleArray = requireNotNull(dOrNull(key)) { "$name: $key is none" }
    fun dOrNull(key: String): DoubleArray? {
        val v = requireNotNull(fields[key]) { "$name: missing $key" }
        return if (v == listOf("none")) null else DoubleArray(v.size) { num(v[it]) }
    }
    fun scalar(key: String): Double = d(key).single()
    fun scalarOrNull(key: String): Double? = dOrNull(key)?.single()
    override fun toString(): String = name

    private fun num(s: String): Double = when (s) { "nan" -> Double.NaN; "inf" -> Double.POSITIVE_INFINITY; "-inf" -> Double.NEGATIVE_INFINITY; else -> s.toDouble() }
}

internal class RefFile(val header: Map<String, DoubleArray>, val cases: List<RefCase>) {
    fun case(name: String): RefCase = cases.single { it.name == name }
}

internal object StatsReferenceVectors {
    fun load(file: String): RefFile {
        val text = requireNotNull(StatsReferenceVectors::class.java.getResourceAsStream("/stats/$file")) {
            "missing /stats/$file — regenerate with gen_stats_vectors.py"
        }.bufferedReader().readText()
        val header = LinkedHashMap<String, DoubleArray>()
        val cases = ArrayList<RefCase>()
        var name: String? = null
        var fields = LinkedHashMap<String, List<String>>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(' ')
            when {
                parts[0] == "case" -> { name = parts[1]; fields = LinkedHashMap() }
                parts[0] == "end" -> { cases += RefCase(requireNotNull(name), fields); name = null }
                name == null -> header[parts[0]] = DoubleArray(parts.size - 1) { parts[it + 1].toDouble() }
                else -> fields[parts[0]] = parts.drop(1)
            }
        }
        check(cases.isNotEmpty()) { "no cases in $file" }
        return RefFile(header, cases)
    }

    /** |actual - expected| ≤ abs + rel·|expected|, with a readable message. */
    fun close(label: String, expected: Double, actual: Double, rel: Double, abs: Double = 0.0) {
        val tol = abs + rel * kotlin.math.abs(expected)
        if (!(kotlin.math.abs(actual - expected) <= tol))
            throw AssertionError("$label: expected $expected, actual $actual (|Δ|=${kotlin.math.abs(actual - expected)}, tol=$tol)")
    }

    fun maxAbs(v: DoubleArray): Double = v.fold(0.0) { m, x -> max(m, abs(x)) }

    /** Upper-triangle order used in the fixtures: xx, yy, zz, xy, xz, yz. */
    fun sym6(m: DoubleArray): DoubleArray = doubleArrayOf(m[0], m[4], m[8], m[1], m[2], m[5])
}
