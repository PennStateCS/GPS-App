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
 * Maps IFC4 map conversion values onto [ModelGeoreferencing.ProjectedGrid]. IFC states
 * E = Eastings + Scale · (x·cos θ − y·sin θ), N = Northings + Scale · (x·sin θ + y·cos θ), H = OrthogonalHeight + z,
 * with θ given by (XAxisAbscissa, XAxisOrdinate) as the direction of local x in map coordinates; GeoKit's steps are the
 * same with the unit conversion made explicit and the rest of Scale as the horizontal factor.
 *
 * Assumptions, stated because the IFC specification text was not consulted in this iteration and implementations
 * differ: an omitted `MapUnit` means the project length unit; Eastings, Northings and OrthogonalHeight are in the map
 * unit; local z is converted from the project unit to metres but never grid-scaled. Rejected as ambiguous rather than guessed: omitted Scale with different project and map
 * units, and a Scale more than 1 % away from the unit ratio. The vertical reference and projection must be supplied by
 * the caller (IFC carries only datum names); [IfcProjectedCrs.verticalDatum] is copied into the notes.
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
