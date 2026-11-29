package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.abs
import kotlin.math.max

/**
 * Reads the NumPy / SciPy reference vectors in `src/test/resources/calibration/` written by
 * `libs/geokit-ar/tools/calibration/gen_calibration_vectors.py` (format and conventions documented there).
 */
internal class CalCase(val name: String, private val fields: Map<String, List<String>>) {
    val expect: String? get() = fields["expect"]?.single()
    fun has(key: String): Boolean = key in fields
    fun strings(key: String): List<String> = requireNotNull(fields[key]) { "$name: missing $key" }
    fun d(key: String): DoubleArray = requireNotNull(dOrNull(key)) { "$name: $key is none" }
    fun dOrNull(key: String): DoubleArray? {
        val v = strings(key)
        return if (v == listOf("none")) null else DoubleArray(v.size) { num(v[it]) }
    }
    fun scalar(key: String): Double = d(key).single()

    /** Controls in fixture order; ids from the fixture or c0..cN-1. */
    fun controls(weights: DoubleArray = d("w")): List<ControlPoint> {
        val s = d("src"); val t = d("tgt")
        val ids = if (has("ids")) strings("ids") else List(weights.size) { "c$it" }
        return List(weights.size) { i ->
            ControlPoint(ids[i], CalibrationPoint(s[3 * i], s[3 * i + 1], s[3 * i + 2]),
                CalibrationPoint(t[3 * i], t[3 * i + 1], t[3 * i + 2]), weights[i])
        }
    }

    /** Largest absolute coordinate (sets the floating-point floor of every comparison). */
    val magnitude: Double get() = max(CalibrationReferenceVectors.maxAbs(d("src")), CalibrationReferenceVectors.maxAbs(d("tgt")))

    override fun toString(): String = name

    private fun num(s: String): Double = when (s) { "nan" -> Double.NaN; "inf" -> Double.POSITIVE_INFINITY; "-inf" -> Double.NEGATIVE_INFINITY; else -> s.toDouble() }
}

internal object CalibrationReferenceVectors {
    fun load(file: String): List<CalCase> {
        val text = requireNotNull(CalibrationReferenceVectors::class.java.getResourceAsStream("/calibration/$file")) {
            "missing /calibration/$file — regenerate with gen_calibration_vectors.py"
        }.bufferedReader().readText()
        val cases = ArrayList<CalCase>()
        var name: String? = null
        var fields = LinkedHashMap<String, List<String>>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(' ')
            when (parts[0]) {
                "case" -> { name = parts[1]; fields = LinkedHashMap() }
                "end" -> { cases += CalCase(requireNotNull(name), fields); name = null }
                else -> fields[parts[0]] = parts.drop(1)
            }
        }
        check(cases.isNotEmpty())
        return cases
    }

    fun close(label: String, expected: Double, actual: Double, rel: Double, abs: Double = 0.0) {
        val tol = abs + rel * kotlin.math.abs(expected)
        if (!(kotlin.math.abs(actual - expected) <= tol))
            throw AssertionError("$label: expected $expected, actual $actual (|Δ|=${kotlin.math.abs(actual - expected)}, tol=$tol)")
    }

    /** Angular difference in degrees, in (-180, 180]. */
    fun angleDiffDeg(a: Double, b: Double): Double = Math.IEEEremainder(a - b, 360.0)

    fun maxAbs(v: DoubleArray): Double = v.fold(0.0) { m, x -> max(m, abs(x)) }

    /** Unit roundoff of the coordinates: one ulp of the largest magnitude. */
    fun ulp(magnitude: Double): Double = Math.ulp(max(magnitude, 1.0))

    fun residualsOf(r: ResidualReport): DoubleArray =
        r.residuals.flatMap { listOf(it.delta.eastM, it.delta.northM, it.delta.upM) }.toDoubleArray()

    fun objective(r: ResidualReport, w: DoubleArray): Double =
        r.residuals.indices.sumOf { i -> val d = r.residuals[i].delta; w[i] * (d.eastM * d.eastM + d.northM * d.northM + d.upM * d.upM) }
}
