package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Box3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.ElevationScaling
import io.github.pennstatecs.geokit.projection.GridGroundScale
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import io.github.pennstatecs.geokit.projection.SpcsZones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class GeoreferenceValidationTest {
    private val prov = GeoreferenceProvenance(GeoreferenceAuthority.AUTHORITATIVE, "test fixture")
    private val paNorth = SpcsZones.byEpsg(6562)!!
    private val nad83 = FrameEpoch("NAD83(2011)", 2010.0)
    private val ell = VerticalReference.Ellipsoidal(Ellipsoid.GRS80)
    private val cad = ModelFrame(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP)
    // State College area, inside PA North.
    private val origin = paNorth.projection.forward(40.80, -77.86).let { TargetPosition(it.first, it.second, 330.0) }

    private fun grid(scale: Double = 1.0, interp: LengthInterpretation = LengthInterpretation.GRID, vertical: VerticalReference = ell,
                     frame: FrameEpoch = nad83, crs: String = "EPSG:6562", o: TargetPosition = origin, p: GeoreferenceProvenance = prov) =
        ModelGeoreferencing.ProjectedGrid(cad, crs, paNorth.projection, frame, o, 0.3, scale, interp, vertical, p)

    @Test fun cleanSmallSiteGetsOneAffinePlacementThatMatchesTheExactMapToTolerance() {
        val g = grid()
        val box = Box3(Vector3(-60.0, -40.0, 0.0), Vector3(60.0, 40.0, 25.0))
        val r = GeoreferenceValidation.validate(g, box, workingFrame = nad83, toleranceM = 0.005)
        assertFalse(r.toString(), r.hasErrors); assertTrue(r.issues.isEmpty())
        val plan = r.plan as PlacementPlan.LocalApproximation
        // Grid lengths: scaled by 1/c in plan, not vertically, so affine; the nearest similarity adds only (1/c − 1)·25 m.
        assertFalse(plan.isSimilarity)
        val c = plan.approximation.scale.combinedFactor
        assertEquals(0.0, plan.similarityExtraErrorM, kotlin.math.abs(1 / c - 1) * 25.0 * 1.01 + 1e-12)
        assertTrue(plan.similarityExtraErrorM > 0.0)
        // Independent check: the plan's affine against inverse projection + LocalEnu at random model points.
        val enu = LocalEnu(plan.reference.latDeg, plan.reference.lonDeg, plan.reference.heightM, Ellipsoid.GRS80)
        val rnd = Random(1)
        repeat(50) {
            val m = Vector3(rnd.nextDouble(-60.0, 60.0), rnd.nextDouble(-40.0, 40.0), rnd.nextDouble(0.0, 25.0))
            val t = g.toTarget(m)
            val (lat, lon) = ProjectionMethod.inverse(paNorth.projection, t.x, t.y)!!
            val e = enu.toEnu(lat, lon, t.z)
            val err = (plan.modelToEnu.applyPoint(m) - Vector3(e[0], e[1], e[2])).norm
            assertTrue("error $err", err <= 0.005)
        }
    }

    @Test fun largeModelNeedsPerPointProjection() {
        val r = GeoreferenceValidation.validate(grid(), Box3(Vector3(-15_000.0, -15_000.0, 0.0), Vector3(15_000.0, 15_000.0, 50.0)), toleranceM = 0.01)
        val plan = r.plan as PlacementPlan.PerPointProjection
        assertTrue(plan.distortion.maxErrorM > 0.01)
        assertTrue(r.has(GeoreferenceIssueCode.EXTENT_EXCEEDS_LOCAL_APPROXIMATION))
        assertFalse(r.hasErrors)
    }

    @Test fun frameMismatchIsAnErrorAndNothingIsTransformed() {
        val r = GeoreferenceValidation.validate(grid(), workingFrame = FrameEpoch("WGS84(G2139)", 2026.5))
        assertTrue(r.has(GeoreferenceIssueCode.FRAME_MISMATCH)); assertTrue(r.hasErrors)
        // Fail-safe: the plan to act on is blocked. The calculation in the georeferencing's own frame is kept for
        // diagnostics only (contract corrected: it used to be returned as the plan itself).
        assertTrue(r.plan is PlacementPlan.Blocked); assertTrue(r.executablePlan == null)
        assertTrue(r.diagnosticPlan is PlacementPlan.LocalApproximation)
    }

    @Test fun missingEpochAndNonAuthoritativeProvenanceAreWarnings() {
        val r = GeoreferenceValidation.validate(grid(frame = FrameEpoch("NAD83(2011)", null), p = GeoreferenceProvenance(GeoreferenceAuthority.INFERRED, "fit")))
        assertTrue(r.has(GeoreferenceIssueCode.EPOCH_MISSING)); assertTrue(r.has(GeoreferenceIssueCode.NOT_AUTHORITATIVE)); assertFalse(r.hasErrors)
    }

    @Test fun orthometricHeightsBlockGeodeticPlanningWithoutInventingAGeoid() {
        val r = GeoreferenceValidation.validate(grid(vertical = VerticalReference.Orthometric("NAVD88", null)))
        assertEquals(ValidationSeverity.ERROR, r.severityOf(GeoreferenceIssueCode.ORTHOMETRIC_HEIGHTS))
        assertTrue(r.plan is PlacementPlan.Blocked)
        assertTrue((r.diagnosticPlan as PlacementPlan.Unavailable).reason.contains("geoid"))
    }

    @Test fun missingProjectionIsAnError() {
        val g = ModelGeoreferencing.ProjectedGrid(cad, "EPSG:9999", null, nad83, origin, 0.0, 1.0, LengthInterpretation.GRID, ell, prov)
        val r = GeoreferenceValidation.validate(g)
        assertTrue(r.has(GeoreferenceIssueCode.NO_PROJECTION)); assertTrue(r.plan is PlacementPlan.Blocked)
        assertTrue(r.diagnosticPlan is PlacementPlan.Unavailable)
    }

    @Test fun zoneExtentAndCrsIdentityAreChecked() {
        // Pittsburgh is in PA South, not PA North.
        val outside = paNorth.projection.forward(40.0, -80.5).let { TargetPosition(it.first, it.second, 300.0) }
        assertTrue(GeoreferenceValidation.validate(grid(o = outside)).has(GeoreferenceIssueCode.ORIGIN_OUTSIDE_ZONE))
        assertTrue(GeoreferenceValidation.validate(grid(crs = "local:abc")).has(GeoreferenceIssueCode.UNKNOWN_CRS))
    }

    @Test fun scaleIsCheckedAgainstTheLengthInterpretation() {
        assertTrue(GeoreferenceValidation.validate(grid(scale = 0.9999)).has(GeoreferenceIssueCode.GRID_MODEL_SCALED))
        val (lat, lon) = ProjectionMethod.inverse(paNorth.projection, origin.x, origin.y)!!
        val cf = GridGroundScale.at(paNorth.projection, lat, lon, origin.z).combinedFactor
        val good = GeoreferenceValidation.validate(grid(scale = cf, interp = LengthInterpretation.GROUND))
        assertFalse(good.has(GeoreferenceIssueCode.GROUND_SCALE_INCONSISTENT))
        val bad = GeoreferenceValidation.validate(grid(scale = cf + 5e-5, interp = LengthInterpretation.GROUND))
        assertTrue(bad.has(GeoreferenceIssueCode.GROUND_SCALE_INCONSISTENT))
        // A ground-length model's scale cancels the combined factor: placed in ENU it is rigid.
        val plan = good.plan as PlacementPlan.LocalApproximation
        assertTrue(plan.isSimilarity); assertEquals(1.0, plan.similarity!!.scale, 1e-9); assertEquals(0.0, plan.similarityExtraErrorM, 1e-9)
    }

    @Test fun anisotropicElevationScalingIsNotASimilarity() {
        val r = GeoreferenceValidation.validate(grid(), Box3(Vector3(-50.0, -50.0, 0.0), Vector3(50.0, 50.0, 10.0)),
            elevationScaling = ElevationScaling.ANISOTROPIC)
        val plan = r.plan as PlacementPlan.LocalApproximation
        assertFalse(plan.isSimilarity); assertTrue(plan.similarity != null)
    }

    @Test fun localGridsNeedControlAndTangentPlanesAreExact() {
        val site = ModelGeoreferencing.LocalEngineering(cad, "Site grid A", TargetPosition(5000.0, 5000.0, 100.0), 0.1, 1.0, VerticalReference.LocalDatum("FF=100"), prov)
        val r = GeoreferenceValidation.validate(site)
        assertTrue(r.plan is PlacementPlan.ControlRegistrationRequired)
        assertTrue(r.has(GeoreferenceIssueCode.NO_GEODETIC_RELATION)); assertTrue(r.has(GeoreferenceIssueCode.LOCAL_VERTICAL_DATUM))
        val ltp = ModelGeoreferencing.LocalTangentPlane(cad, GeodeticPosition(40.8, -77.86, 330.0), Ellipsoid.GRS80, nad83, 0.2, prov)
        val plan = GeoreferenceValidation.validate(ltp).plan as PlacementPlan.TangentPlane
        val p = Vector3(3.0, 4.0, 5.0)
        val t = ltp.toTarget(p)
        assertEquals(0.0, (plan.modelToEnu.applyPoint(p) - Vector3(t.x, t.y, t.z)).norm, 1e-12)
    }
}
