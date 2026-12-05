package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.datum.FrameKind
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Box3
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.GridGroundScale
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import io.github.pennstatecs.geokit.projection.SpcsZones
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * Fail-safe contract of [GeoreferenceValidation], typed frame and epoch checks ([FrameCompatibility]), and the validated
 * plan → [ModelPlacementPipeline] path checked end to end against the exact map (inverse projection, then geodetic → ENU).
 */
class GeoreferenceFailSafeTest {
    private val prov = GeoreferenceProvenance(GeoreferenceAuthority.AUTHORITATIVE, "test fixture")
    private val paNorth = SpcsZones.byEpsg(6562)!!
    private val nad83 = FrameEpoch("NAD83(2011)", 2010.0)
    private val ell = VerticalReference.Ellipsoidal(Ellipsoid.GRS80)
    private val cad = ModelFrame(ModelLengthUnit.METRE, ModelAxes.X_EAST_Y_NORTH_Z_UP)

    // Western PA North, 2.25° west of the central meridian (−77.75°): convergence ≈ −1.5°, so a missing grid → ENU
    // rotation would misplace a point 30 m away by ≈ 0.8 m.
    private val west = paNorth.projection.forward(41.5, -80.0).let { TargetPosition(it.first, it.second, 350.0) }

    private fun grid(frame: FrameEpoch = nad83, model: ModelFrame = cad, scale: Double = 1.0, interp: LengthInterpretation = LengthInterpretation.GRID,
                     vertical: VerticalReference = ell, o: TargetPosition = west, rot: Double = 0.3) =
        ModelGeoreferencing.ProjectedGrid(model, "EPSG:6562", paNorth.projection, frame, o, rot, scale, interp, vertical, prov)

    private val box = Box3(Vector3(-40.0, -30.0, 0.0), Vector3(40.0, 30.0, 20.0))

    /** Exact: model → grid (georeferencing) → inverse projection → ENU about [ref]. */
    private fun exactEnu(g: ModelGeoreferencing.ProjectedGrid, ref: GeodeticPosition, m: Vector3): Vector3 {
        val t = g.toTarget(m)
        val (lat, lon) = ProjectionMethod.inverse(paNorth.projection, t.x, t.y)!!
        val e = LocalEnu(ref.latDeg, ref.lonDeg, ref.heightM, Ellipsoid.GRS80).toEnu(lat, lon, t.z)
        return Vector3(e[0], e[1], e[2])
    }

    // ---- §5 fail-safe placement ----

    @Test fun frameMismatchCannotProduceAnExecutablePlacement() {
        val r = GeoreferenceValidation.validate(grid(), box, workingFrame = FrameEpoch("ITRF2020", 2026.5))
        assertEquals(ValidationSeverity.ERROR, r.severityOf(GeoreferenceIssueCode.FRAME_MISMATCH))
        val blocked = r.plan as PlacementPlan.Blocked
        assertTrue(blocked.blockingIssues.any { it.code == GeoreferenceIssueCode.FRAME_MISMATCH })
        assertNull(r.executablePlan)
        assertNull(r.placementPipeline())
        // Diagnostics remain: what would have been planned, and the frame comparison.
        assertTrue(r.diagnosticPlan is PlacementPlan.LocalApproximation)
        assertSame(r.diagnosticPlan, blocked.diagnostic)
        assertEquals(FrameRelation.DIFFERENT_FRAME, r.frameCompatibility!!.frameRelation)
        assertTrue(blocked.reason.contains("FRAME_MISMATCH"))
    }

    @Test fun unrecognisedDifferentFrameLabelsAreAMismatch() {
        val r = GeoreferenceValidation.validate(grid(frame = FrameEpoch("NAD83(CSRS)", 2010.0)), box, workingFrame = nad83)
        assertEquals(FrameRelation.UNRECOGNISED_DIFFERENT_LABEL, r.frameCompatibility!!.frameRelation)
        assertEquals(ValidationSeverity.ERROR, r.severityOf(GeoreferenceIssueCode.FRAME_MISMATCH))
        assertNull(r.executablePlan)
    }

    @Test fun unsupportedVerticalReferenceCannotSilentlyProducePlacement() {
        for (v in listOf(VerticalReference.Orthometric("NAVD88", "GEOID18"), VerticalReference.LocalDatum("Site FF = 100.00"))) {
            val r = GeoreferenceValidation.validate(grid(vertical = v), box, workingFrame = nad83)
            assertTrue(r.hasErrors)
            assertTrue(r.plan is PlacementPlan.Blocked)
            assertNull(r.executablePlan); assertNull(r.placementPipeline())
            assertTrue(r.diagnosticPlan is PlacementPlan.Unavailable)
        }
        // A site grid is placed by control, so a site vertical datum is only information there.
        val site = ModelGeoreferencing.LocalEngineering(cad, "Site grid A", TargetPosition(5000.0, 5000.0, 100.0), 0.1, 1.0,
            VerticalReference.Orthometric("NAVD88", null), prov)
        val rs = GeoreferenceValidation.validate(site)
        assertEquals(ValidationSeverity.INFO, rs.severityOf(GeoreferenceIssueCode.ORTHOMETRIC_HEIGHTS))
        assertTrue(rs.plan is PlacementPlan.ControlRegistrationRequired)
    }

    @Test fun missingMetadataIsExplicit() {
        // No working frame: stated, not silently skipped.
        val r = GeoreferenceValidation.validate(grid(), box)
        assertEquals(ValidationSeverity.WARNING, r.severityOf(GeoreferenceIssueCode.WORKING_FRAME_UNSPECIFIED))
        assertNull(r.frameCompatibility)
        // A missing epoch in a global (dynamic) frame cannot be bounded: blocking.
        val itrf = GeoreferenceValidation.validate(grid(frame = FrameEpoch("ITRF2020", null)), box, workingFrame = FrameEpoch("ITRF2020", 2026.5))
        assertEquals(ValidationSeverity.ERROR, itrf.severityOf(GeoreferenceIssueCode.EPOCH_MISSING))
        assertNull(itrf.executablePlan)
        // ... and in a plate-fixed frame it is a warning.
        val nad = GeoreferenceValidation.validate(grid(frame = FrameEpoch("NAD83(2011)", null)), box, workingFrame = nad83)
        assertEquals(ValidationSeverity.WARNING, nad.severityOf(GeoreferenceIssueCode.EPOCH_MISSING))
        assertNotNull(nad.executablePlan)
        // The working side missing counts too.
        val w = GeoreferenceValidation.validate(grid(frame = FrameEpoch("ITRF2020", 2026.5)), box, workingFrame = FrameEpoch("ITRF2020", null))
        assertEquals(ValidationSeverity.ERROR, w.severityOf(GeoreferenceIssueCode.EPOCH_MISSING))
    }

    @Test fun warningsAreDistinguishableFromErrorsAndDoNotBlock() {
        val r = GeoreferenceValidation.validate(grid(scale = 0.9999), box, workingFrame = nad83)
        assertEquals(ValidationSeverity.WARNING, r.severityOf(GeoreferenceIssueCode.GRID_MODEL_SCALED))
        assertTrue(r.errors.isEmpty()); assertEquals(1, r.warnings.size)
        assertFalse(r.hasErrors)
        assertSame(r.diagnosticPlan, r.plan)
        assertNotNull(r.executablePlan)
    }

    @Test fun validPlacementStillWorks() {
        val r = GeoreferenceValidation.validate(grid(), box, workingFrame = nad83, toleranceM = 0.005)
        assertTrue(r.toString(), r.issues.isEmpty())
        val p = r.executablePlan as PlacementPlan.LocalApproximation
        assertSame(r.plan, p)
        assertNotNull(r.placementPipeline())
    }

    // ---- §6 frames and epochs ----

    @Test fun frameLabelsResolveWithoutGuessing() {
        assertEquals(ReferenceFrame.NAD83_2011, FrameCompatibility.resolve("NAD83(2011)"))
        assertEquals(ReferenceFrame.NAD83_2011, FrameCompatibility.resolve("nad83-2011"))
        assertEquals(ReferenceFrame.NAD83_2011, FrameCompatibility.resolve(" NAD 83 (2011) "))
        assertEquals(ReferenceFrame.WGS84_G2139, FrameCompatibility.resolve("WGS84(G2139)"))
        assertEquals(ReferenceFrame.WGS84, FrameCompatibility.resolve("WGS 84"))
        assertEquals(ReferenceFrame.WGS84_AS_ITRF2014, FrameCompatibility.resolve("WGS84 (ITRF2014)"))
        assertNull(FrameCompatibility.resolve("NAD83(CSRS)"))
        assertNull(FrameCompatibility.resolve("NAD83")) // which realisation is not guessed
        // Every frame is reachable by its id and display name, and no two frames share a key.
        for (f in ReferenceFrame.entries) {
            assertEquals(f, FrameCompatibility.resolve(f.id)); assertEquals(f, FrameCompatibility.resolve(f.displayName))
        }
    }

    @Test fun staticAndDynamicFramesAndEveryEpochCase() {
        fun a(m: FrameEpoch, w: FrameEpoch, tol: Double = 0.01) = FrameCompatibility.assess(m, w, tol)
        // Same dynamic frame, matching epochs.
        a(FrameEpoch("ITRF2020", 2026.5), FrameEpoch("itrf2020", 2026.5)).let {
            assertEquals(FrameRelation.SAME_FRAME, it.frameRelation); assertEquals(FrameKind.GLOBAL, it.kind)
            assertEquals(EpochRelation.MATCH, it.epochRelation); assertTrue(it.isCompatible)
        }
        // Static (plate-fixed) frame.
        assertEquals(FrameKind.PLATE_FIXED, a(nad83, nad83).kind)
        // Differing epochs: 0.05 yr × 0.1 m/yr = 5 mm ≤ 10 mm; 0.5 yr → 50 mm > 10 mm.
        a(FrameEpoch("ITRF2020", 2026.50), FrameEpoch("ITRF2020", 2026.55)).let {
            assertEquals(EpochRelation.DIFFERS_WITHIN_TOLERANCE, it.epochRelation)
            assertEquals(0.005, it.motionBoundM!!, 1e-12); assertTrue(it.isCompatible)
        }
        a(FrameEpoch("ITRF2020", 2026.0), FrameEpoch("ITRF2020", 2026.5)).let {
            assertEquals(EpochRelation.DIFFERS_BEYOND_TOLERANCE, it.epochRelation); assertFalse(it.isCompatible)
        }
        // Unknown epoch.
        assertEquals(EpochRelation.MISSING, a(FrameEpoch("ITRF2020", null), FrameEpoch("ITRF2020", 2026.0)).epochRelation)
        // Different frames: epochs are not compared, nothing is transformed.
        a(FrameEpoch("ITRF2020", 2026.0), FrameEpoch("ITRF2014", 2026.0)).let {
            assertEquals(FrameRelation.DIFFERENT_FRAME, it.frameRelation); assertEquals(EpochRelation.NOT_APPLICABLE, it.epochRelation)
            assertNull(it.kind); assertFalse(it.isCompatible)
        }
        // Alias with identical numbers.
        assertEquals(FrameRelation.ALIAS, a(FrameEpoch("WGS84 (ITRF2014)", 2020.0), FrameEpoch("ITRF2014", 2020.0)).frameRelation)
        // Unrecognised but identical label: matched by label only, kind unknown.
        a(FrameEpoch("Local realisation X", 2020.0), FrameEpoch("local realisation x", 2020.0)).let {
            assertEquals(FrameRelation.UNRECOGNISED_SAME_LABEL, it.frameRelation); assertNull(it.kind); assertFalse(it.isCompatible)
        }
        // Ensemble.
        assertTrue(a(FrameEpoch("WGS 84", 2020.0), FrameEpoch("WGS 84", 2020.0)).ensemble)
    }

    @Test fun epochMatchWindowStillRespectsAnUnusuallySmallTolerance() {
        // Epochs ~9 h apart (dt = 1e-4 yr < EPOCH_MATCH_YEARS); assumed motion = 1e-4 × 0.1 = 10 µm.
        val m = FrameEpoch("ITRF2020", 2026.5000); val w = FrameEpoch("ITRF2020", 2026.5001)
        // At an ordinary tolerance the 10 µm motion is negligible: a match.
        FrameCompatibility.assess(m, w, 0.01).let {
            assertEquals(EpochRelation.MATCH, it.epochRelation); assertTrue(it.isCompatible)
        }
        // At a sub-motion tolerance (1 µm) the 10 µm motion exceeds it, so the match window must not hide it.
        FrameCompatibility.assess(m, w, 1e-6).let {
            assertEquals(EpochRelation.DIFFERS_BEYOND_TOLERANCE, it.epochRelation); assertFalse(it.isCompatible)
        }
    }

    @Test fun epochAndFrameIssuesHaveTheirSeverities() {
        fun v(m: FrameEpoch, w: FrameEpoch, tol: Double = 0.01) = GeoreferenceValidation.validate(grid(frame = m), box, workingFrame = w, toleranceM = tol)
        v(FrameEpoch("ITRF2020", 2026.50), FrameEpoch("ITRF2020", 2026.55)).let {
            assertEquals(ValidationSeverity.WARNING, it.severityOf(GeoreferenceIssueCode.EPOCH_DIFFERS)); assertNotNull(it.executablePlan)
        }
        v(FrameEpoch("ITRF2020", 2020.0), FrameEpoch("ITRF2020", 2026.5)).let {
            assertEquals(ValidationSeverity.ERROR, it.severityOf(GeoreferenceIssueCode.EPOCH_MISMATCH)); assertNull(it.executablePlan)
        }
        v(FrameEpoch("WGS84 (ITRF2014)", 2020.0), FrameEpoch("ITRF2014", 2020.0)).let {
            assertEquals(ValidationSeverity.INFO, it.severityOf(GeoreferenceIssueCode.FRAME_ALIAS)); assertNotNull(it.executablePlan)
        }
        v(FrameEpoch("Local X", 2020.0), FrameEpoch("Local X", 2020.0)).let {
            assertEquals(ValidationSeverity.WARNING, it.severityOf(GeoreferenceIssueCode.FRAME_UNRECOGNISED)); assertNotNull(it.executablePlan)
        }
        v(FrameEpoch("Local X", null), FrameEpoch("Local X", 2020.0)).let {
            assertEquals(ValidationSeverity.ERROR, it.severityOf(GeoreferenceIssueCode.EPOCH_MISSING)) // kind unknown: not bounded
        }
        assertEquals(ValidationSeverity.ERROR, v(FrameEpoch("WGS 84", 2020.0), FrameEpoch("WGS 84", 2020.0)).severityOf(GeoreferenceIssueCode.FRAME_ENSEMBLE))
        assertEquals(ValidationSeverity.WARNING, v(FrameEpoch("WGS 84", 2020.0), FrameEpoch("WGS 84", 2020.0), tol = 5.0).severityOf(GeoreferenceIssueCode.FRAME_ENSEMBLE))
    }

    // ---- §7 validated plan → pipeline, end to end ----

    @Test fun pipelineFromPlanMatchesTheExactMapWithFeetAndNonTrivialAxes() {
        // US survey feet, glTF axes (−X east, +Z north, +Y up), rotated, 2.25° off the central meridian.
        val model = ModelFrame(ModelLengthUnit.US_SURVEY_FOOT, ModelAxes.GLTF_Z_NORTH)
        val g = grid(model = model, rot = -0.7)
        val ftBox = Box3(Vector3(-120.0, 0.0, -90.0), Vector3(120.0, 60.0, 90.0)) // x: −east, y: up, z: north (feet)
        val r = GeoreferenceValidation.validate(g, ftBox, workingFrame = nad83, toleranceM = 0.005)
        assertTrue(r.toString(), r.issues.isEmpty())
        val plan = r.executablePlan as PlacementPlan.LocalApproximation
        assertTrue("convergence ${plan.approximation.convergenceRad}", abs(Math.toDegrees(plan.approximation.convergenceRad)) > 1.0)
        val pipe = r.placementPipeline()!!
        // Composite equals the plan's affine.
        val rnd = Random(7)
        var worst = 0.0
        repeat(200) {
            val m = Vector3(rnd.nextDouble(-120.0, 120.0), rnd.nextDouble(0.0, 60.0), rnd.nextDouble(-90.0, 90.0))
            assertEquals(0.0, (pipe.toWorking(m) - plan.modelToEnu.applyPoint(m)).norm, 1e-9)
            worst = maxOf(worst, (pipe.toWorking(m) - exactEnu(g, plan.reference, m)).norm)
        }
        // Within the sampled distortion (≤ tolerance). A missing grid → ENU stage would be ≈ 0.8 m off at 30 m, a
        // doubled foot conversion ≈ 25 m off.
        assertTrue("worst $worst", worst <= 0.005)
        // The trace passes through metres in ENU axes before the georeferencing stage.
        val trace = pipe.trace(Vector3(-10.0, 3.0, 20.0)).map { it.first.role to it.second }
        val axesOut = trace.single { it.first == PlacementStageRole.MODEL_AXES }.second
        val f = 1200.0 / 3937.0
        assertEquals(0.0, (axesOut - Vector3(10.0 * f, 20.0 * f, 3.0 * f)).norm, 1e-12)
    }

    @Test fun groundLengthModelIsRigidInEnuAndGridLengthModelIsScaled() {
        val (lat, lon) = ProjectionMethod.inverse(paNorth.projection, west.x, west.y)!!
        val cf = GridGroundScale.at(paNorth.projection, lat, lon, west.z).combinedFactor
        assertTrue("combined factor $cf should differ from 1 by > 10 ppm", abs(cf - 1) > 1e-5)
        val ground = grid(scale = cf, interp = LengthInterpretation.GROUND)
        val gr = GeoreferenceValidation.validate(ground, box, workingFrame = nad83)
        val gp = gr.placementPipeline()!!
        val gridM = GeoreferenceValidation.validate(grid(), box, workingFrame = nad83).placementPipeline()!!
        // The plan is taken about the extent centre, 10 m above the origin, where the combined factor is cfc.
        val cfc = GridGroundScale.at(paNorth.projection, lat, lon, west.z + 10.0).combinedFactor
        val a = Vector3(-30.0, 0.0, 0.0); val b = Vector3(30.0, 0.0, 0.0)
        // Ground lengths survive into ENU up to the factor's height dependence (cf/cfc − 1 ≈ 1.6 ppm, from the 10 m);
        // grid lengths are divided by the factor. 2·10⁻⁷ relative covers the single elevation-factor approximation
        // (≤ 1.6·10⁻⁷ at 300 m, see ElevationScaling).
        assertEquals(60.0 * cf / cfc, (gp.toWorking(b) - gp.toWorking(a)).norm, 60.0 * 2e-7)
        assertEquals(60.0 / cfc, (gridM.toWorking(b) - gridM.toWorking(a)).norm, 60.0 * 2e-7)
        val ref = gr.executablePlan!!.reference
        val rnd = Random(3)
        repeat(50) {
            val m = Vector3(rnd.nextDouble(-40.0, 40.0), rnd.nextDouble(-30.0, 30.0), rnd.nextDouble(0.0, 20.0))
            assertTrue((gp.toWorking(m) - exactEnu(ground, ref, m)).norm <= 0.01)
        }
    }

    @Test fun embeddedTransformPivotAndRegistrationComposeInTheirFrames() {
        val g = grid()
        val r = GeoreferenceValidation.validate(g, box, workingFrame = nad83, toleranceM = 0.005)
        val plan = r.executablePlan!!
        val embedded = Affine3.of(RigidTransform3(Rotation3.fromAxisAngle(Vector3.Z, 0.2), Vector3(5.0, -2.0, 1.0)))
        val adj = PivotAdjustment(Vector3(3.0, 4.0, 0.0), Rotation3.fromAxisAngle(Vector3.Z, 0.01), 1.0, Vector3(0.002, -0.001, 0.0005))
        val reg = RigidTransform3(Rotation3.fromAxisAngle(Vector3(0.1, 0.2, 1.0).unit(), 1e-4), Vector3(0.01, -0.02, 0.003))
        val pipe = r.placementPipeline(embedded = embedded, adjustment = adj, registrationCorrection = reg)!!
        val rnd = Random(11)
        repeat(50) {
            val m = Vector3(rnd.nextDouble(-30.0, 30.0), rnd.nextDouble(-20.0, 20.0), rnd.nextDouble(0.0, 15.0))
            // Independent order: embedded in model space, exact map to ENU, adjustment, then registration.
            val enu = exactEnu(g, plan.reference, embedded.applyPoint(m))
            val expected = Affine3.of(reg).applyPoint(adj.applyPoint(enu))
            assertTrue((pipe.toWorking(m) - expected).norm <= 0.005)
        }
        assertEquals(listOf(PlacementStageRole.EMBEDDED_TRANSFORM, PlacementStageRole.MODEL_UNITS, PlacementStageRole.MODEL_AXES,
            PlacementStageRole.GEOREFERENCING, PlacementStageRole.MODEL_ADJUSTMENT, PlacementStageRole.REGISTRATION_CORRECTION),
            pipe.stages.map { it.role })
    }

    @Test fun embeddedTransformOutsideTheValidatedExtentNeedsRevalidation() {
        val g = grid()
        val small = GeoreferenceValidation.validate(g, box, workingFrame = nad83, toleranceM = 0.01)
        val smallBound = (small.executablePlan as PlacementPlan.LocalApproximation).distortion.maxErrorM
        // An embedded shift of several km in model space moves the geometry far outside `box`.
        val embedded = Affine3.translation(Vector3(8000.0, 0.0, 0.0))
        val pipe = small.placementPipeline(embedded = embedded)!!
        // The pipeline still composes exactly as (single affine) ∘ embedded: units, axes and grid→ENU are each applied
        // once, with no surprise from the shift.
        val rnd = Random(21)
        repeat(40) {
            val m = Vector3(rnd.nextDouble(-40.0, 40.0), rnd.nextDouble(-30.0, 30.0), rnd.nextDouble(0.0, 20.0))
            assertEquals(0.0, (pipe.toWorking(m) - small.executablePlan!!.modelToEnu.applyPoint(embedded.applyPoint(m))).norm, 1e-9)
        }
        // But the validated bound describes only `box`. Re-validating over the post-embedded extent either refuses a
        // single affine (per-point plan, no executable plan) or reports a strictly larger bound — so the small-box bound
        // must not be trusted for the shifted geometry.
        val shiftedBox = Box3(box.min + Vector3(8000.0, 0.0, 0.0), box.max + Vector3(8000.0, 0.0, 0.0))
        val big = GeoreferenceValidation.validate(g, Box3(box.min, shiftedBox.max), workingFrame = nad83, toleranceM = 0.01)
        val bigExec = big.executablePlan as? PlacementPlan.LocalApproximation
        assertTrue("enlarged extent must not keep the small bound (small=$smallBound)",
            bigExec == null || bigExec.distortion.maxErrorM > smallBound)
    }

    @Test fun inverseAndRebaseKeepAbsolutePositionsAndMillimetreAdjustments() {
        val g = grid()
        val r = GeoreferenceValidation.validate(g, box, workingFrame = nad83, toleranceM = 0.005)
        val adj = PivotAdjustment(Vector3.ZERO, translation = Vector3(0.001, 0.0, 0.0))
        val base = r.placementPipeline()!!
        val pipe = r.placementPipeline(adjustment = adj)!!
        val moved = pipe.withWorkingOrigin(TargetPosition(812.5, -431.25, 17.0))
        val rnd = Random(5)
        repeat(50) {
            val m = Vector3(rnd.nextDouble(-40.0, 40.0), rnd.nextDouble(-30.0, 30.0), rnd.nextDouble(0.0, 20.0))
            val t0 = pipe.toTarget(m); val t1 = moved.toTarget(m)
            assertEquals(t0.x, t1.x, 1e-9); assertEquals(t0.y, t1.y, 1e-9); assertEquals(t0.z, t1.z, 1e-9)
            val back = moved.toModel(t1)!!
            assertEquals(0.0, (back - m).norm, 1e-9)
            // The 1 mm adjustment survives exactly (to 1e-9 m), east only.
            val d = pipe.toWorking(m) - base.toWorking(m)
            assertEquals(0.001, d.x, 1e-9); assertEquals(0.0, d.y, 1e-9); assertEquals(0.0, d.z, 1e-9)
        }
        // A working origin given at construction is equivalent to rebasing.
        val direct = r.placementPipeline(workingOrigin = TargetPosition(812.5, -431.25, 17.0), adjustment = adj)!!
        val m = Vector3(10.0, -5.0, 3.0)
        assertEquals(0.0, (direct.toWorking(m) - moved.toWorking(m)).norm, 1e-9)
    }

    @Test fun tangentPlanePlanGivesAPipelineThatMatchesTheGeoreferencing() {
        val ltp = ModelGeoreferencing.LocalTangentPlane(cad, GeodeticPosition(40.8, -77.86, 330.0), Ellipsoid.GRS80, nad83, 0.2, prov)
        val r = GeoreferenceValidation.validate(ltp, workingFrame = nad83)
        val pipe = r.placementPipeline()!!
        val p = Vector3(3.0, 4.0, 5.0)
        val t = ltp.toTarget(p)
        assertEquals(0.0, (pipe.toWorking(p) - Vector3(t.x, t.y, t.z)).norm, 1e-12)
        assertEquals(0.0, (pipe.toWorking(p) - r.executablePlan!!.modelToEnu.applyPoint(p)).norm, 1e-12)
    }
}
