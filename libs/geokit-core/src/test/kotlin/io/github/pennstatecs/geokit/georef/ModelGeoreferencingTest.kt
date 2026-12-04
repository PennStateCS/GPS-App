package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.GridGroundScale
import io.github.pennstatecs.geokit.projection.Lcc2
import io.github.pennstatecs.geokit.projection.Utm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.random.Random

class ModelGeoreferencingTest {
    private val prov = GeoreferenceProvenance(GeoreferenceAuthority.AUTHORITATIVE, "test fixture")
    private val nad83 = FrameEpoch("NAD83(2011)", 2010.0)
    private val metresCad = ModelFrame(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP)
    private val paNorth = Lcc2(40 + 10.0 / 60, -77.75, 40 + 53.0 / 60, 41 + 57.0 / 60, 600_000.0, 0.0)

    private fun projected(rot: Double = 0.0, scale: Double = 1.0, frame: ModelFrame = metresCad, v: VerticalReference = VerticalReference.Ellipsoidal(Ellipsoid.GRS80)) =
        ModelGeoreferencing.ProjectedGrid(frame, "EPSG:6564", paNorth, nad83, TargetPosition(600_123.0, 120_456.0, 350.0),
            rot, scale, LengthInterpretation.GRID, v, prov)

    @Test fun projectedOriginRotationAndRoundTrip() {
        // 90° CCW: model +X (east-mapped) points to grid north.
        val g = projected(rot = PI / 2)
        val t = g.toTarget(Vector3(10.0, 0.0, 2.0))
        assertEquals(600_123.0, t.x, 1e-9); assertEquals(120_466.0, t.y, 1e-9); assertEquals(352.0, t.z, 1e-12)
        val r = Random(1)
        repeat(100) {
            val p = Vector3(r.nextDouble(-500.0, 500.0), r.nextDouble(-500.0, 500.0), r.nextDouble(-20.0, 20.0))
            val back = projected(rot = 0.37, scale = 0.99995).let { it.toModel(it.toTarget(p)) }
            assertEquals(0.0, (back - p).norm, 1e-9)
        }
        // IFC-style axis direction.
        assertEquals(PI / 6, ModelGeoreferencing.rotationFromXAxis(sqrt(3.0), 1.0), 1e-15)
    }

    @Test fun unitsAndAxisConventions() {
        val feet = projected(frame = ModelFrame(ModelLengthUnit.US_SURVEY_FOOT, ModelAxes.X_EAST_Y_NORTH_Z_UP))
        assertEquals(600_123.0 + 1200.0 / 3937.0 * 1000, feet.toTarget(Vector3(1000.0, 0.0, 0.0)).x, 1e-9)
        // glTF (+Y up, +Z north, −X east): model (−1, 2, 3) is 1 m east, 3 m north, 2 m up.
        val gltf = projected(frame = ModelFrame(ModelLengthUnit.METRE, ModelAxes.GLTF_Z_NORTH))
        val t = gltf.toTarget(Vector3(-1.0, 2.0, 3.0))
        assertEquals(1.0, t.x - 600_123.0, 1e-9); assertEquals(3.0, t.y - 120_456.0, 1e-9); assertEquals(2.0, t.z - 350.0, 1e-12)
        assertEquals(0.0, (gltf.toModel(t) - Vector3(-1.0, 2.0, 3.0)).norm, 1e-9)
        assertThrows(IllegalArgumentException::class.java) { ModelAxes(SignedAxis.POS_X, SignedAxis.POS_Y, SignedAxis.NEG_Z) }
        assertThrows(IllegalArgumentException::class.java) { ModelAxes(SignedAxis.POS_X, SignedAxis.NEG_X, SignedAxis.POS_Z) }
    }

    @Test fun groundModelScalesHorizontallyOnly() {
        val factor = GridGroundScale(0.99996, 400.0, 41.0)
        val g = ModelGeoreferencing.ProjectedGrid.groundModel(metresCad, "EPSG:6564", paNorth, nad83,
            TargetPosition(600_000.0, 100_000.0, 400.0), 0.0, factor, VerticalReference.Ellipsoidal(Ellipsoid.GRS80), prov)
        val t = g.toTarget(Vector3(1000.0, 0.0, 10.0))
        assertEquals(1000.0 * factor.combinedFactor, t.x - 600_000.0, 1e-9)
        assertEquals(410.0, t.z, 1e-12)
        assertEquals(LengthInterpretation.GROUND, g.interpretation)
        assertNull(g.localSimilarity())
    }

    @Test fun geodeticConversionsAndRefusals() {
        val g = projected()
        val value = g.toGeodetic(Vector3(0.0, 0.0, 0.0)) as GeodeticResult.Value
        val (e, n) = paNorth.forward(value.position.latDeg, value.position.lonDeg)
        assertEquals(600_123.0, e, 1e-6); assertEquals(120_456.0, n, 1e-6)
        assertEquals("NAD83(2011)", value.frame.frameId)
        val ortho = projected(v = VerticalReference.Orthometric("NAVD 88", "GEOID18"))
        assertTrue(ortho.toGeodetic(Vector3.ZERO) is GeodeticResult.Unavailable)
        val noProjection = ModelGeoreferencing.ProjectedGrid(metresCad, "EPSG:9999", null, nad83, TargetPosition(0.0, 0.0, 0.0),
            0.0, 1.0, LengthInterpretation.GRID, VerticalReference.Ellipsoidal(Ellipsoid.GRS80), prov)
        assertTrue(noProjection.toGeodetic(Vector3.ZERO) is GeodeticResult.Unavailable)
        val site = ModelGeoreferencing.LocalEngineering(metresCad, "Site grid A", TargetPosition(5000.0, 5000.0, 100.0), 0.1, 1.0,
            VerticalReference.LocalDatum("FFL = 100.000"), prov)
        assertTrue(site.toGeodetic(Vector3.ZERO) is GeodeticResult.Unavailable)
        assertEquals(0.0, (site.toModel(site.toTarget(Vector3(3.0, 4.0, 5.0))) - Vector3(3.0, 4.0, 5.0)).norm, 1e-12)
    }

    @Test fun localTangentPlaneMatchesLocalEnuAndEcefOrigin() {
        val origin = GeodeticPosition(40.8, -77.86, 350.0)
        val ltp = ModelGeoreferencing.LocalTangentPlane(ModelFrame(ModelLengthUnit.MILLIMETRE, ModelAxes.X_EAST_Y_NORTH_Z_UP), origin,
            Ellipsoid.WGS84, FrameEpoch("WGS84(G2139)", 2024.5), 0.0, prov)
        val p = Vector3(12_000.0, -5_000.0, 1_500.0)   // millimetres
        val geo = (ltp.toGeodetic(p) as GeodeticResult.Value).position
        val ref = LocalEnu(40.8, -77.86, 350.0, Ellipsoid.WGS84).toGeodetic(12.0, -5.0, 1.5)
        assertEquals(ref.latDeg, geo.latDeg, 1e-12); assertEquals(ref.heightM, geo.heightM, 1e-9)
        assertEquals(0.0, (ltp.fromGeodetic(geo) - p).norm, 1e-5)
        val ecef = Ellipsoid.WGS84.toEcef(origin)
        val fromEcef = ModelGeoreferencing.LocalTangentPlane.fromEcefOrigin(metresCad, ecef.xM, ecef.yM, ecef.zM, Ellipsoid.WGS84,
            FrameEpoch("WGS84(G2139)", 2024.5), 0.0, prov)
        assertEquals(40.8, fromEcef.originGeodetic.latDeg, 1e-10)
    }

    @Test fun invalidAndIncompleteMetadataIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { projected(scale = 0.0) }
        assertThrows(IllegalArgumentException::class.java) { projected(scale = 0.3048) }   // a unit error, not a grid factor
        assertThrows(IllegalArgumentException::class.java) { projected(rot = Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { FrameEpoch("", null) }
        assertThrows(IllegalArgumentException::class.java) { FrameEpoch("ITRF2020", 1500.0) }
        assertThrows(IllegalArgumentException::class.java) { GeoreferenceProvenance(GeoreferenceAuthority.INFERRED, " ") }
        assertThrows(IllegalArgumentException::class.java) { VerticalReference.Orthometric("", null) }
        assertThrows(IllegalArgumentException::class.java) { ModelGeoreferencing.rotationFromXAxis(0.0, 0.0) }
        // Rotation is normalized to (−π, π].
        assertEquals(-PI / 2, projected(rot = 3 * PI / 2).rotationRad, 1e-15)
    }

    @Test fun utmLargeCoordinateOriginKeepsMillimetres() {
        val utm = Utm.projection(18, 'N')
        val g = ModelGeoreferencing.ProjectedGrid(metresCad, "EPSG:32618", utm, FrameEpoch("WGS84(G2139)", 2024.0),
            TargetPosition(445_000.123, 4_515_000.456, 300.0), 0.25, 1.0, LengthInterpretation.GRID,
            VerticalReference.Ellipsoidal(Ellipsoid.WGS84), prov)
        val p = Vector3(0.001, 0.002, 0.0)
        assertEquals(0.0, (g.toModel(g.toTarget(p)) - p).norm, 1e-9)
    }
}
