package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Box3
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class ModelPlacementPipelineTest {
    private val prov = GeoreferenceProvenance(GeoreferenceAuthority.AUTHORITATIVE, "test fixture")
    private val utmOrigin = TargetPosition(512_345.678, 4_456_789.012, 351.25)

    private fun grid(unit: ModelLengthUnit, axes: ModelAxes, rot: Double, scale: Double, origin: TargetPosition = utmOrigin) =
        ModelGeoreferencing.LocalEngineering(ModelFrame(unit, axes), "UTM-sized site grid", origin, rot, scale, VerticalReference.LocalDatum("site"), prov)

    private fun diff(a: TargetPosition, b: TargetPosition) = Vector3(a.x - b.x, a.y - b.y, a.z - b.z).norm

    @Test fun reproducesModelGeoreferencingForEveryUnitAndAxisConvention() {
        val r = Random(2)
        for (unit in ModelLengthUnit.values()) for (axes in listOf(ModelAxes.X_EAST_Y_NORTH_Z_UP, ModelAxes.GLTF_Z_NORTH)) {
            val g = grid(unit, axes, 0.4321, 0.99987)
            val pipe = ModelPlacementPipeline.of(g)
            repeat(20) {
                val p = Vector3(r.nextDouble(-2e3, 2e3), r.nextDouble(-2e3, 2e3), r.nextDouble(-50.0, 50.0))
                assertTrue(diff(pipe.toTarget(p), g.toTarget(p)) < 2e-9)
                assertEquals(0.0, (pipe.toModel(g.toTarget(p))!! - p).norm, 1e-8 / unit.metres)
                // localAffine is the same map relative to a working origin.
                val w = TargetPosition(512_000.0, 4_456_000.0, 300.0)
                val l = g.localAffine(w).applyPoint(p); val t = g.toTarget(p)
                assertEquals(0.0, Vector3(t.x - w.x - l.x, t.y - w.y - l.y, t.z - w.z - l.z).norm, 2e-9)
            }
        }
    }

    @Test fun horizontalScaleMakesTheChainAffineNotSimilar() {
        val g = grid(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP, 0.1, 0.9999)
        assertEquals(null, ModelPlacementPipeline.of(g).composite.toSimilarity())
        val unscaled = grid(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP, 0.1, 1.0)
        assertTrue(ModelPlacementPipeline.of(unscaled).composite.toSimilarity() != null)
    }

    @Test fun millimetreAdjustmentSurvivesAtProjectedAndEcefMagnitudes() {
        val ecefLike = TargetPosition(1_115_000.123, -4_843_000.456, 3_983_000.789)
        for (origin in listOf(utmOrigin, ecefLike)) {
            val g = grid(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP, 0.7, 1.0, origin)
            val base = ModelPlacementPipeline.of(g)
            val nudged = ModelPlacementPipeline.of(g, adjustment = PivotAdjustment(Vector3.ZERO, translation = Vector3(0.001, 0.0, 0.0)))
            val p = Vector3(123.456, -78.9, 4.5)
            // In the working frame the difference is exact to rounding of site-sized numbers.
            assertEquals(0.001, (nudged.toWorking(p) - base.toWorking(p)).x, 1e-13) // spacing of doubles near 150 m is 2.8e-14
            // Absolute coordinates differ by 1 mm to within the double spacing at 10⁶–10⁷ m (≤ 1e-9 m).
            assertEquals(0.001, nudged.toTarget(p).x - base.toTarget(p).x, 2e-9)
        }
    }

    @Test fun matchesAnExactDecimalReferenceAtEcefMagnitudes() {
        // Reference: the same double-valued matrix entries, composed in 60-digit decimal arithmetic in ABSOLUTE
        // coordinates. The pipeline composes relative to the working origin; it must agree to the output's own spacing.
        val mc = MathContext(60)
        val origin = TargetPosition(1_115_000.123, -4_843_000.456, 3_983_000.789)
        val g = grid(ModelLengthUnit.US_SURVEY_FOOT, ModelAxes.GLTF_Z_NORTH, 1.234, 0.99993, origin)
        val pivotW = Vector3(40.0, -25.0, 3.0)
        val rot = Rotation3.fromAxisAngle(Vector3(0.1, 0.2, 0.97).unit(), 0.013)
        val adj = PivotAdjustment(pivotW, rot, 1.0, Vector3(0.0123, -0.0045, 0.0007))
        val pipe = ModelPlacementPipeline.of(g, adjustment = adj)
        fun bd(x: Double) = BigDecimal(x)
        val c = cos(g.rotationRad); val s = sin(g.rotationRad); val h = g.horizontalScale; val u = ModelLengthUnit.US_SURVEY_FOOT.metres
        val rm = rot.matrixRowMajor()
        val r = Random(4)
        repeat(20) {
            val p = Vector3(r.nextDouble(-3000.0, 3000.0), r.nextDouble(-100.0, 100.0), r.nextDouble(-3000.0, 3000.0))
            // glTF axes: east = −x, north = +z, up = +y.
            val l = listOf(bd(-p.x).multiply(bd(u), mc), bd(p.z).multiply(bd(u), mc), bd(p.y).multiply(bd(u), mc))
            val t = listOf(
                bd(origin.x).add(bd(h).multiply(bd(c).multiply(l[0], mc).subtract(bd(s).multiply(l[1], mc), mc), mc), mc),
                bd(origin.y).add(bd(h).multiply(bd(s).multiply(l[0], mc).add(bd(c).multiply(l[1], mc), mc), mc), mc),
                bd(origin.z).add(l[2], mc))
            val piv = listOf(bd(origin.x).add(bd(pivotW.x)), bd(origin.y).add(bd(pivotW.y)), bd(origin.z).add(bd(pivotW.z)))
            val d = List(3) { t[it].subtract(piv[it], mc) }
            val tr = listOf(adj.translation.x, adj.translation.y, adj.translation.z)
            val out = List(3) { i -> piv[i].add((0..2).fold(BigDecimal.ZERO) { acc, j -> acc.add(bd(rm[3 * i + j]).multiply(d[j], mc), mc) }, mc).add(bd(tr[i]), mc) }
            val got = pipe.toTarget(p)
            val err = maxOf((bd(got.x).subtract(out[0])).abs().toDouble(), (bd(got.y).subtract(out[1])).abs().toDouble(), (bd(got.z).subtract(out[2])).abs().toDouble())
            assertTrue("error $err", err < 2e-9)
        }
    }

    @Test fun changingTheWorkingOriginKeepsEveryAbsolutePosition() {
        val g = grid(ModelLengthUnit.MILLIMETRE, ModelAxes.GLTF_Z_NORTH, -2.0, 1.00002)
        val pipe = ModelPlacementPipeline.of(g,
            embedded = Affine3.fromTrs(Vector3(1000.0, 0.0, -500.0), Rotation3.fromAxisAngle(Vector3.Y, 0.3), Vector3(1.0, 1.0, 1.0)),
            adjustment = PivotAdjustment(Vector3(5.0, 5.0, 0.0), Rotation3.fromAxisAngle(Vector3.Z, 0.01), 1.0, Vector3(0.02, 0.0, 0.0)),
            registrationCorrection = RigidTransform3(Rotation3.fromAxisAngle(Vector3.Z, -0.002), Vector3(0.01, -0.03, 0.005)))
        val moved = pipe.withWorkingOrigin(TargetPosition(511_000.0, 4_457_500.0, 0.0))
        val r = Random(8)
        repeat(30) {
            val p = Vector3(r.nextDouble(-5e4, 5e4), r.nextDouble(-5e3, 5e3), r.nextDouble(-5e4, 5e4))
            assertTrue(diff(pipe.toTarget(p), moved.toTarget(p)) < 3e-9)
        }
    }

    @Test fun stagesAreCheckedForOrderAndTaggedByKind() {
        val g = grid(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP, 0.3, 1.0)
        val adj = PivotAdjustment(Vector3.ZERO, translation = Vector3(1.0, 0.0, 0.0))
        val pipe = ModelPlacementPipeline.of(g, adjustment = adj)
        val p = Vector3(3.0, 4.0, 5.0)
        // Coordinate conversions alone are the georeferencing; the physical adjustment is separate.
        val conv = pipe.compositeOf(PlacementStageKind.COORDINATE_CONVERSION)
        assertEquals(0.0, (conv.applyPoint(p) - g.localAffine(g.origin).applyPoint(p)).norm, 1e-12)
        assertEquals(0.0, (pipe.compositeOf(PlacementStageKind.PHYSICAL_ADJUSTMENT).applyPoint(p) - adj.applyPoint(p)).norm, 0.0)
        assertEquals(pipe.toWorking(p), pipe.trace(p).last().second)
        assertThrows(IllegalArgumentException::class.java) {
            ModelPlacementPipeline(g.origin, listOf(
                PlacementStage("geo", PlacementStageRole.GEOREFERENCING, Affine3.IDENTITY),
                PlacementStage("units", PlacementStageRole.MODEL_UNITS, Affine3.IDENTITY)))
        }
        // Inserting a stage puts it at its canonical position.
        val withReg = pipe.with(PlacementStage("reg", PlacementStageRole.REGISTRATION_CORRECTION, Affine3.translation(Vector3(0.0, 0.0, 0.1))))
        assertEquals(PlacementStageRole.REGISTRATION_CORRECTION, withReg.stages.last().role)
        val withEmb = pipe.with(PlacementStage("emb", PlacementStageRole.EMBEDDED_TRANSFORM, Affine3.IDENTITY))
        assertEquals(PlacementStageRole.EMBEDDED_TRANSFORM, withEmb.stages.first().role)
    }

    @Test fun normalsAndBoundsFollowTheAxisConvention() {
        val g = grid(ModelLengthUnit.CENTIMETRE, ModelAxes.GLTF_Z_NORTH, 0.0, 1.0)
        val pipe = ModelPlacementPipeline.of(g)
        // glTF +Y is up; +Z is north; +X is west.
        assertEquals(0.0, (pipe.normal(Vector3.Y)!! - Vector3.Z).norm, 1e-15)
        assertEquals(0.0, (pipe.normal(Vector3.X)!! + Vector3.X).norm, 1e-15)
        val b = pipe.bounds(Box3(Vector3(0.0, 0.0, 0.0), Vector3(100.0, 200.0, 300.0)))
        assertEquals(0.0, (b.min - Vector3(-1.0, 0.0, 0.0)).norm, 1e-12); assertEquals(0.0, (b.max - Vector3(0.0, 3.0, 2.0)).norm, 1e-12)
    }

    @Test fun localTangentPlaneGeoreferencingIsReproduced() {
        val ltp = ModelGeoreferencing.LocalTangentPlane(ModelFrame(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP),
            io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition(40.79, -77.86, 350.0), Ellipsoid.GRS80, FrameEpoch("NAD83(2011)", 2010.0), 0.25, prov)
        val pipe = ModelPlacementPipeline.of(ltp)
        val p = Vector3(10.0, 20.0, 3.0)
        assertTrue(diff(pipe.toTarget(p), ltp.toTarget(p)) < 1e-12)
    }
}
