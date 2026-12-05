package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.projection.SpcsProjection
import kotlin.math.abs

/**
 * The values of an IFC `IfcMapConversion` (IFC4), as written in the file. [eastings], [northings] and
 * [orthogonalHeight] are in the map unit; [scale] is null when the attribute is omitted.
 */
public class IfcMapConversion(
    public val eastings: Double,
    public val northings: Double,
    public val orthogonalHeight: Double,
    public val xAxisAbscissa: Double = 1.0,
    public val xAxisOrdinate: Double = 0.0,
    public val scale: Double? = null,
) {
    init {
        require(listOf(eastings, northings, orthogonalHeight, xAxisAbscissa, xAxisOrdinate).all(Double::isFinite)) { "Values must be finite" }
        require(scale == null || (scale.isFinite() && scale > 0)) { "Scale must be finite and positive" }
    }
}

/**
 * The values of an IFC `IfcProjectedCRS`. [name] is the CRS identifier as written (for example "EPSG:6565");
 * [mapUnit] is null when `MapUnit` is omitted. Datum names are reported, not interpreted.
 */
public class IfcProjectedCrs(
    public val name: String,
    public val geodeticDatum: String? = null,
    public val verticalDatum: String? = null,
    public val mapUnit: ModelLengthUnit? = null,
) { init { require(name.isNotBlank()) { "CRS name is required" } } }

/** How `IfcMapConversion.Scale` was interpreted. */
public enum class IfcScaleInterpretation {
    /** Scale equals the ratio of project to map length units: a unit conversion only (the IFC4 definition). */
    UNIT_CONVERSION,
    /**
     * Scale differs from the unit ratio by less than 1 %: the remainder is taken as a grid/ground scale factor, as some
     * authoring tools and later IFC versions do. IFC4 does not define this use; confirm it with the model's author.
     */
    UNIT_CONVERSION_AND_GRID_SCALE,
}

public class IfcGeoreferenceMapping internal constructor(
    public val georeferencing: ModelGeoreferencing.ProjectedGrid,
    public val scaleInterpretation: IfcScaleInterpretation,
    notes: List<String>,
) { public val notes: List<String> = java.util.Collections.unmodifiableList(ArrayList(notes)) }

/**
 * Maps the values of an IFC `IfcMapConversion` onto [ModelGeoreferencing.ProjectedGrid]. Per the specification
 * (buildingSMART IFC4 ADD2 TC1, entity `IfcMapConversion`; explicit equations on the IFC4.3 `IfcMapConversionScaled`
 * page) one Scale converts the engineering length unit to the map length unit and applies equally to local x, y and z;
 * the result is rotated about z by θ, then translated:
 *   E = Eastings + Scale · (x·cos θ − y·sin θ)
 *   N = Northings + Scale · (x·sin θ + y·cos θ)
 *   H = OrthogonalHeight + Scale · z
 * θ is the direction of local x in map coordinates, from (XAxisAbscissa, XAxisOrdinate); Eastings, Northings and
 * OrthogonalHeight are in the map unit. GeoKit reproduces this: the project→metre model-unit step carries the Scale unit
 * conversion on all three axes (so height gets Scale·z, as the spec requires), and any part of Scale beyond the unit
 * ratio is taken as a horizontal grid/ground factor — a map-plane factor that, unlike the unit conversion, is not
 * applied to height.
 *
 * Checked against the specification (2026-12-04) and consistent with it. The points below are modelling choices, noted
 * because IFC leaves them to the exchange or because GeoKit is deliberately stricter than the literal default:
 *  - An omitted `MapUnit` is taken as the project default length unit (IFC: the project's units in context).
 *  - IFC's Scale default of 1.0 is applied only when the project and map units are equal. When they differ and Scale is
 *    omitted the file is internally inconsistent, so GeoKit rejects it rather than apply a 1.0 that would misplace the
 *    model by the unit ratio; a Scale more than 1 % from the unit ratio is likewise rejected as ambiguous.
 *  - `IfcMapConversionScaled` (axis-dependent FactorX/FactorY/FactorZ, added in IFC4X3) is not supported: unequal
 *    horizontal factors are an anisotropic map that [ModelGeoreferencing.ProjectedGrid]'s single horizontal scale
 *    cannot represent. Equal factors reduce to the common Scale handled here.
 *  - The vertical reference and projection are supplied by the caller (IFC carries only datum names);
 *    [IfcProjectedCrs.verticalDatum] and geodetic datum are copied into the notes.
 */
public object IfcGeoreferencing {
    public fun toProjectedGrid(
        conversion: IfcMapConversion,
        crs: IfcProjectedCrs,
        projectLengthUnit: ModelLengthUnit,
        frame: FrameEpoch,
        vertical: VerticalReference,
        projection: SpcsProjection?,
        provenance: GeoreferenceProvenance,
    ): IfcGeoreferenceMapping {
        val notes = ArrayList<String>()
        val mapUnit = crs.mapUnit ?: projectLengthUnit.also { notes.add("MapUnit omitted: project length unit (${it.name}) assumed") }
        val unitRatio = projectLengthUnit.metres / mapUnit.metres
        val scale = conversion.scale ?: run {
            require(abs(unitRatio - 1) <= 1e-12) { "Scale omitted but project unit ${projectLengthUnit.name} differs from map unit ${mapUnit.name}: ambiguous" }
            1.0
        }
        val residual = scale / unitRatio
        val interpretation = when {
            abs(residual - 1) <= 1e-9 -> IfcScaleInterpretation.UNIT_CONVERSION
            abs(residual - 1) < 0.01 -> IfcScaleInterpretation.UNIT_CONVERSION_AND_GRID_SCALE.also {
                notes.add("Scale $scale ≠ unit ratio $unitRatio; remainder $residual used as a grid/ground factor (not defined by IFC4)")
            }
            else -> throw IllegalArgumentException("Scale $scale is neither the unit ratio $unitRatio nor within 1 % of it")
        }
        crs.verticalDatum?.let { notes.add("IFC vertical datum: $it (not interpreted; vertical reference supplied by caller)") }
        crs.geodeticDatum?.let { notes.add("IFC geodetic datum: $it (frame supplied by caller: ${frame.frameId})") }
        val m = mapUnit.metres
        val g = ModelGeoreferencing.ProjectedGrid(
            ModelFrame(projectLengthUnit, ModelAxes.X_EAST_Y_NORTH_Z_UP), crs.name, projection, frame,
            TargetPosition(conversion.eastings * m, conversion.northings * m, conversion.orthogonalHeight * m),
            ModelGeoreferencing.rotationFromXAxis(conversion.xAxisAbscissa, conversion.xAxisOrdinate),
            if (interpretation == IfcScaleInterpretation.UNIT_CONVERSION) 1.0 else residual,
            if (interpretation == IfcScaleInterpretation.UNIT_CONVERSION) LengthInterpretation.GRID else LengthInterpretation.GROUND,
            vertical, provenance)
        return IfcGeoreferenceMapping(g, interpretation, notes)
    }
}
