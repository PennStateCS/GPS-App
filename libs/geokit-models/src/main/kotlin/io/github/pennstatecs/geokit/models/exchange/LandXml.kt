package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.georef.ModelLengthUnit
import io.github.pennstatecs.geokit.survey.HorizontalAlignment
import io.github.pennstatecs.geokit.survey.HorizontalElement
import io.github.pennstatecs.geokit.survey.Pvi
import io.github.pennstatecs.geokit.survey.VerticalProfile

/** A LandXML `CgPoint`, converted to metres. [elevationM] is null when the point has only two coordinates. */
public class LandXmlPoint internal constructor(
    public val name: String,
    public val northM: Double,
    public val eastM: Double,
    public val elevationM: Double?,
    public val code: String?,
)

/**
 * A LandXML `Alignment`. [horizontal] is null when the geometry used only unsupported elements; [profile] is the first
 * `ProfAlign` that could be read. [unsupported] names every element that was skipped (for example `Spiral`), so a
 * partial reading is never silent: when it is not empty, the alignment is INCOMPLETE and must not be used as if whole.
 */
public class LandXmlAlignment internal constructor(
    public val name: String,
    public val horizontal: HorizontalAlignment?,
    public val profile: VerticalProfile?,
    unsupported: List<String>,
) {
    public val unsupported: List<String> = java.util.Collections.unmodifiableList(ArrayList(unsupported))
    public val isComplete: Boolean get() = unsupported.isEmpty() && horizontal != null
}

/**
 * The supported content of a LandXML document, in metres.
 *
 * - [sourceUnit]: the document's declared linear unit; every length here has been converted from it.
 * - [coordinateSystem]: the `CoordinateSystem` element's attributes as written (for example `epsgCode`,
 *   `horizontalDatum`, `verticalDatum`). They are reported, not interpreted: the reader does not validate them.
 */
public class LandXmlDocument internal constructor(
    public val version: String?,
    public val sourceUnit: ModelLengthUnit,
    coordinateSystem: Map<String, String>,
    points: List<LandXmlPoint>,
    alignments: List<LandXmlAlignment>,
    warnings: List<String>,
    surfaces: List<LandXmlSurface> = emptyList(),
) {
    /** TIN surfaces (`Surfaces/Surface`), as meshes in (east, north, elevation) metres. */
    public val surfaces: List<LandXmlSurface> = java.util.Collections.unmodifiableList(ArrayList(surfaces))
    public val coordinateSystem: Map<String, String> = java.util.Collections.unmodifiableMap(LinkedHashMap(coordinateSystem))
    public val points: List<LandXmlPoint> = java.util.Collections.unmodifiableList(ArrayList(points))
    public val alignments: List<LandXmlAlignment> = java.util.Collections.unmodifiableList(ArrayList(alignments))
    public val warnings: List<String> = java.util.Collections.unmodifiableList(ArrayList(warnings))
}

/**
 * Reader for a LandXML 1.x subset: units, coordinate system attributes, `CgPoints`, TIN `Surfaces` ([LandXmlSurface]),
 * and `Alignments` with `Line` and `Curve` horizontal elements and `ProfAlign` profiles of `PVI` and `ParaCurve` (symmetric parabolas).
 *
 * LandXML writes coordinates NORTHING first ("N E [Z]"); this reader returns named fields so the order cannot be
 * confused. Curves are read from Start, Center, End and `rot` (cw/ccw); a stated radius or length that disagrees with
 * the geometry beyond [geometryToleranceM] is an error rather than silently preferred. Spirals, `CircCurve` and
 * unsymmetric parabolas are not supported and are listed in [LandXmlAlignment.unsupported]. Anything else in the file
 * is ignored. Parsing uses [BoundedXml] (no DTDs or entities; bounded size and depth). Every rejection is an
 * [IllegalArgumentException].
 */
public object LandXml {
    public fun read(text: String, limits: XmlLimits = XmlLimits(), geometryToleranceM: Double = 1e-3): LandXmlDocument {
        require(geometryToleranceM.isFinite() && geometryToleranceM > 0) { "Tolerance must be positive" }
        val root = BoundedXml.parse(text, limits)
        require(root.name == "LandXML") { "Root element is <${root.name}>, not <LandXML>" }
        val warnings = ArrayList<String>()
        val unit = unit(root, warnings)
        val m = unit.metres
        val points = root.children("CgPoints").flatMap { it.children("CgPoint") }.mapIndexed { k, p ->
            val c = numbers(p.text, "CgPoint ${p.attribute("name") ?: k}")
            require(c.size == 2 || c.size == 3) { "CgPoint ${p.attribute("name") ?: k} needs 2 or 3 coordinates" }
            LandXmlPoint(p.attribute("name") ?: p.attribute("oID") ?: "#$k", c[0] * m, c[1] * m, c.getOrNull(2)?.times(m), p.attribute("code"))
        }
        val alignments = root.children("Alignments").flatMap { it.children("Alignment") }.mapIndexed { k, a -> alignment(a, k, m, geometryToleranceM) }
        val surfaces = root.children("Surfaces").flatMap { it.children("Surface") }.mapIndexedNotNull { k, s -> LandXmlTin.read(s, k, m, ::numbers, warnings) }
        return LandXmlDocument(root.attribute("version"), unit, root.child("CoordinateSystem")?.attributes ?: emptyMap(), points, alignments, warnings, surfaces)
    }

    private fun unit(root: XmlElement, warnings: MutableList<String>): ModelLengthUnit {
        val units = root.child("Units")
        val declared = units?.children?.firstOrNull { it.name == "Metric" || it.name == "Imperial" }?.attribute("linearUnit")
        if (declared == null) { warnings.add("No linear unit declared; metres assumed"); return ModelLengthUnit.METRE }
        return when (declared) {
            "meter" -> ModelLengthUnit.METRE
            "millimeter" -> ModelLengthUnit.MILLIMETRE
            "centimeter" -> ModelLengthUnit.CENTIMETRE
            "foot" -> ModelLengthUnit.FOOT
            "USSurveyFoot" -> ModelLengthUnit.US_SURVEY_FOOT
            else -> throw IllegalArgumentException("Unsupported linear unit \"$declared\"")
        }
    }

    private fun alignment(a: XmlElement, k: Int, m: Double, tol: Double): LandXmlAlignment {
        val name = a.attribute("name") ?: "#$k"
        val unsupported = ArrayList<String>()
        val elements = ArrayList<HorizontalElement>()
        for (e in a.child("CoordGeom")?.children.orEmpty()) {
            when (e.name) {
                "Line" -> {
                    val s = pair(e, "Start", name, m); val t = pair(e, "End", name, m)
                    elements.add(HorizontalElement.Line(s.second, s.first, t.second, t.first))
                    e.attribute("length")?.let { checkLength(decimal(it), m, elements.last().lengthM, tol, "$name Line") }
                }
                "Curve" -> {
                    val s = pair(e, "Start", name, m); val c = pair(e, "Center", name, m); val t = pair(e, "End", name, m)
                    val rot = e.attribute("rot")
                    require(rot == "cw" || rot == "ccw") { "$name Curve needs rot=\"cw\" or \"ccw\"" }
                    val arc = HorizontalElement.Arc.fromStartEndCentre(s.second, s.first, t.second, t.first, c.second, c.first, rot == "cw", tol)
                    e.attribute("radius")?.let { r -> val v = decimal(r); require(v != null && kotlin.math.abs(v * m - arc.radiusM) <= tol) { "$name Curve radius $r disagrees with its geometry (${arc.radiusM / m})" } }
                    e.attribute("length")?.let { checkLength(decimal(it), m, arc.lengthM, tol, "$name Curve") }
                    elements.add(arc)
                }
                else -> unsupported.add(e.name)
            }
        }
        val start = a.attribute("staStart")?.let { decimal(it) ?: throw IllegalArgumentException("$name staStart is not a number") }?.times(m) ?: 0.0
        val horizontal = if (elements.isEmpty()) null else HorizontalAlignment(elements, start)
        var profile: VerticalProfile? = null
        for (pa in a.children("Profile").flatMap { it.children("ProfAlign") }) {
            val pvis = ArrayList<Pvi>(); var ok = true
            for (e in pa.children) {
                val v = numbers(e.text, "$name ${e.name}")
                when (e.name) {
                    "PVI" -> { require(v.size == 2) { "$name PVI needs station and elevation" }; pvis.add(Pvi(v[0] * m, v[1] * m)) }
                    "ParaCurve" -> {
                        require(v.size == 2) { "$name ParaCurve needs station and elevation" }
                        val len = e.attribute("length")?.let { decimal(it) } ?: throw IllegalArgumentException("$name ParaCurve needs a length")
                        pvis.add(Pvi(v[0] * m, v[1] * m, len * m))
                    }
                    else -> { unsupported.add("ProfAlign/${e.name}"); ok = false }
                }
            }
            if (ok && profile == null && pvis.size >= 2) profile = VerticalProfile(pvis)
        }
        return LandXmlAlignment(name, horizontal, profile, unsupported)
    }

    private fun checkLength(stated: Double?, m: Double, actual: Double, tol: Double, what: String) {
        require(stated != null && kotlin.math.abs(stated * m - actual) <= tol) { "$what length $stated disagrees with its geometry (${actual / m})" }
    }

    /** (north, east) in metres from a child such as Start; LandXML writes "N E". */
    private fun pair(e: XmlElement, child: String, name: String, m: Double): Pair<Double, Double> {
        val c = e.child(child) ?: throw IllegalArgumentException("$name ${e.name} has no $child")
        val v = numbers(c.text, "$name ${e.name}/$child")
        require(v.size == 2 || v.size == 3) { "$name ${e.name}/$child needs 2 or 3 coordinates" }
        return v[0] * m to v[1] * m
    }

    private fun numbers(text: String, what: String): DoubleArray {
        val parts = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "$what has no coordinates" }
        return DoubleArray(parts.size) { k ->
            val d = decimal(parts[k]); require(d != null) { "$what: \"${parts[k]}\" is not a finite decimal number" }; d
        }
    }

    /** Strict decimal (Java's grammar would also accept hex floats, type suffixes, NaN and Infinity). */
    private val DECIMAL = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
    private fun decimal(t: String): Double? = if (DECIMAL.matches(t)) t.toDouble().takeIf { it.isFinite() } else null
}
