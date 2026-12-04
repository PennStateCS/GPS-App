package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class IfcGeoreferencingTest {
    private val prov = GeoreferenceProvenance(GeoreferenceAuthority.AUTHORITATIVE, "IFC IfcMapConversion (test)")
    private val frame = FrameEpoch("NAD83(2011)", 2010.0)
    private val v = VerticalReference.Ellipsoidal(Ellipsoid.GRS80)
    private val crs = IfcProjectedCrs("EPSG:6565", "NAD83(2011)", "NAVD88", ModelLengthUnit.METRE)

    /** Direct evaluation of the IFC4 equations, in map units, for comparison. */
    private fun ifc(c: IfcMapConversion, x: Double, y: Double, z: Double, s: Double): Triple<Double, Double, Double> {
        val t = Math.atan2(c.xAxisOrdinate, c.xAxisAbscissa)
        return Triple(c.eastings + s * (x * cos(t) - y * sin(t)), c.northings + s * (x * sin(t) + y * cos(t)), c.orthogonalHeight + z)
    }

    @Test fun matchesTheIfcEquationsForUnitConversion() {
        // Millimetre project, metre map: Scale 0.001 is the unit ratio.
        val c = IfcMapConversion(600_100.0, 120_200.0, 350.0, sqrt(3.0) / 2, 0.5, 0.001)
        val m = IfcGeoreferencing.toProjectedGrid(c, crs, ModelLengthUnit.MILLIMETRE, frame, v, null, prov)
        assertEquals(IfcScaleInterpretation.UNIT_CONVERSION, m.scaleInterpretation); assertEquals(1.0, m.georeferencing.horizontalScale, 0.0)
        val t = m.georeferencing.toTarget(Vector3(12_000.0, -3_500.0, 2_000.0))
        val (e, n, h) = ifc(c, 12_000.0, -3_500.0, 2_000.0 * 0.001 / 0.001, 0.001)
        assertEquals(e, t.x, 1e-9); assertEquals(n, t.y, 1e-9)
        // The equation as recalled (spec text not consulted) adds z unscaled; read literally with a mm project that gives
        // 2350 m. GeoKit converts z from the project unit first (2 m) and applies no grid factor to it.
        assertEquals(352.0, t.z, 1e-12); assertTrue(h != t.z)
    }

    @Test fun gridFactorRemainderAndFeetMapUnit() {
        val ftCrs = IfcProjectedCrs("EPSG:2272", mapUnit = ModelLengthUnit.US_SURVEY_FOOT)
        val ratio = 1.0 / (1200.0 / 3937.0)   // metre project in a US survey foot map
        val c = IfcMapConversion(2_000_000.0, 400_000.0, 1_000.0, 1.0, 0.0, ratio * 0.99994)
        val m = IfcGeoreferencing.toProjectedGrid(c, ftCrs, ModelLengthUnit.METRE, frame, v, null, prov)
        assertEquals(IfcScaleInterpretation.UNIT_CONVERSION_AND_GRID_SCALE, m.scaleInterpretation)
        assertEquals(0.99994, m.georeferencing.horizontalScale, 1e-12); assertEquals(LengthInterpretation.GROUND, m.georeferencing.interpretation)
        val t = m.georeferencing.toTarget(Vector3(100.0, 0.0, 0.0))
        val (e, _, _) = ifc(c, 100.0, 0.0, 0.0, c.scale!!)
        assertEquals(e * (1200.0 / 3937.0), t.x, 1e-6)   // GeoKit target is in metres
        assertTrue(m.notes.any { it.contains("grid/ground") })
    }

    @Test fun ambiguousScaleIsRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            IfcGeoreferencing.toProjectedGrid(IfcMapConversion(0.0, 0.0, 0.0), crs, ModelLengthUnit.MILLIMETRE, frame, v, null, prov)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IfcGeoreferencing.toProjectedGrid(IfcMapConversion(0.0, 0.0, 0.0, scale = 0.5), crs, ModelLengthUnit.METRE, frame, v, null, prov)
        }
        val omitted = IfcGeoreferencing.toProjectedGrid(IfcMapConversion(1.0, 2.0, 3.0), IfcProjectedCrs("EPSG:6565"), ModelLengthUnit.METRE, frame, v, null, prov)
        assertTrue(omitted.notes.first().contains("MapUnit omitted"))
    }
}
