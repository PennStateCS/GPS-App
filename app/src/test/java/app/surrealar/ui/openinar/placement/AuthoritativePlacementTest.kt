package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ResolvedModelTransform
import io.github.pennstatecs.geokit.geometry.PivotAdjustment
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.georef.TargetPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Milestone A: pins the authoritative placement representation. The parity test proves
 * [AuthoritativePlacement.fromLegacy] reproduces the live renderer composition
 * ([ResolvedModelTransform.correctionMatrix]) over the same fixture grid as ModelTransformGoldenTest,
 * so migrating callers onto the GeoKit-backed representation is provably behaviour-preserving. The
 * remaining tests exercise the operations Milestone A requires: proper 3D rotation, uniform scale,
 * pivot rotation/scaling, 3D translation, absolute + incremental composition, exact inversion,
 * working-origin rebasing, and Euler only for display.
 *
 * Pure JVM: [ResolvedModelTransform.correctionMatrix] and the GeoKit maths are Android-free.
 */
class AuthoritativePlacementTest {

    private class Model(val bounds: ModelBounds) {
        val maxHalfExtent: Float = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f
    }

    private val models = listOf(
        Model(ModelBounds.fromCenterHalfExtent(0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f)),              // 1 m cube
        Model(ModelBounds.fromMinMax(43.56f, 132.13f, -72.29f, 52.74f, 137.16f, -64.15f)),   // structure far from origin
        Model(ModelBounds.fromCenterHalfExtent(-1200f, 30f, 850f, 300f, 40f, 250f)),          // large site
        Model(ModelBounds.fromCenterHalfExtent(5000f, 100f, -3000f, 2500f, 100f, 2400f)),     // normalised (mm units)
    )

    private val angles = listOf(0f, 90f, 180f, -90f, 270f, 37.25f, -127.9f)

    private val placements: List<Pair<ModelPlacement, Float>> = buildList {
        for (origin in ModelPlacementOrigin.entries) for (yaw in angles) for (pitch in listOf(0f, 90f, -12.5f))
            for (roll in listOf(0f, 180f, 4.75f)) {
                add(ModelPlacement(yawDeg = yaw, pitchDeg = pitch, rollDeg = roll, placementOrigin = origin) to 1f)
                add(
                    ModelPlacement(
                        scale = 2.5f, yawDeg = yaw, pitchDeg = pitch, rollDeg = roll, verticalOffsetM = -0.35f,
                        originOffsetXM = 1.25f, originOffsetYM = -0.5f, originOffsetZM = 3f, placementOrigin = origin,
                        moveEastM = 0.8f, moveNorthM = -2.2f, moveUpM = 0.15f,
                    ) to 0.5f,
                )
                add(
                    ModelPlacement(
                        scale = 0.001f, yawDeg = yaw, pitchDeg = pitch, rollDeg = roll,
                        originOffsetXM = -150f, originOffsetYM = 20f, originOffsetZM = 75f, placementOrigin = origin,
                        moveNorthM = 12f,
                    ) to 3f,
                )
            }
        add(ModelPlacement(verticalOffsetM = 1f) to 1f)
        add(ModelPlacement(moveEastM = 5f, moveNorthM = 5f) to 1f)
        add(ModelPlacement(placementOrigin = ModelPlacementOrigin.BOTTOM_CENTER) to 1f)
        add(ModelPlacement() to 2f)
    }

    @Test
    fun fromLegacy_reproducesTheRendererCorrection() {
        var compared = 0
        var maxRelErr = 0.0
        for (model in models) for ((placement, coordScale) in placements) {
            val expected = ResolvedModelTransform(model.bounds, placement, coordScale, model.maxHalfExtent).correctionMatrix()
            val actual = AuthoritativePlacement.fromLegacy(placement, model.bounds, coordScale, model.maxHalfExtent).rendererColumnMajor()
            for (i in 0 until 16) {
                val scale = maxOf(1.0, abs(expected[i].toDouble()))
                val rel = abs(expected[i].toDouble() - actual[i].toDouble()) / scale
                maxRelErr = maxOf(maxRelErr, rel)
                assertTrue(
                    "element $i of $placement on ${model.bounds}: expected=${expected[i]} actual=${actual[i]}",
                    rel <= 1e-3,
                )
            }
            compared++
        }
        assertTrue(compared > 1000)
        println("AuthoritativePlacement parity: $compared placements, max relative error = $maxRelErr")
    }

    @Test
    fun displayEuler_roundTripsThroughTheQuaternion() {
        val bounds = ModelBounds.fromCenterHalfExtent(0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f)
        for (yaw in angles) for (pitch in listOf(0f, 33f, -57f)) for (roll in listOf(0f, 12f, -80f)) {
            val placement = ModelPlacement(yawDeg = yaw, pitchDeg = pitch, rollDeg = roll)
            val ap = AuthoritativePlacement.fromLegacy(placement, bounds, 1f)
            val (y, p, r) = ap.displayEulerDeg()
            val rebuilt = AuthoritativePlacement.fromDisplayEulerDeg(y, p, r)
            assertTrue("yaw=$yaw pitch=$pitch roll=$roll", ap.adjustment.rotation.isClose(rebuilt, 1e-9))
        }
    }

    @Test
    fun adjustmentInverse_isExact() {
        val adj = PivotAdjustment(
            pivot = Vector3(1.0, -2.0, 3.0),
            rotation = AuthoritativePlacement.fromDisplayEulerDeg(31.0, -17.0, 48.0),
            scale = 1.75,
            translation = Vector3(0.4, -0.9, 2.1),
        )
        val undo = adj.then(adj.inverse())
        for (p in listOf(Vector3(0.0, 0.0, 0.0), Vector3(5.0, -3.0, 8.0), Vector3(-120.0, 44.0, 2.0))) {
            val back = undo.applyPoint(p)
            assertEquals(p.x, back.x, 1e-9); assertEquals(p.y, back.y, 1e-9); assertEquals(p.z, back.z, 1e-9)
        }
    }

    @Test
    fun rotateAndScaleAboutPivot_keepThePivotFixed() {
        val base = AuthoritativePlacement.ofBase(io.github.pennstatecs.geokit.geometry.Affine3.IDENTITY)
        val pivot = Vector3(2.0, 1.0, -4.0)
        val rotated = base.rotatedAboutPivot(pivot, AuthoritativePlacement.fromDisplayEulerDeg(40.0, 25.0, -10.0))
        val scaled = base.scaledAboutPivot(pivot, 3.5)
        val rp = rotated.adjustment.applyPoint(pivot)
        val sp = scaled.adjustment.applyPoint(pivot)
        assertEquals(pivot.x, rp.x, 1e-9); assertEquals(pivot.y, rp.y, 1e-9); assertEquals(pivot.z, rp.z, 1e-9)
        assertEquals(pivot.x, sp.x, 1e-9); assertEquals(pivot.y, sp.y, 1e-9); assertEquals(pivot.z, sp.z, 1e-9)
    }

    @Test
    fun translatedEnu_shiftsInTheEastUpSouthFrame() {
        val base = AuthoritativePlacement.ofBase(io.github.pennstatecs.geokit.geometry.Affine3.IDENTITY)
        val moved = base.translatedEnu(eastM = 3.0, northM = 5.0, upM = -2.0)
        val origin = moved.adjustment.applyPoint(Vector3.ZERO)
        // EUS: east -> +X, up -> +Y, north -> -Z.
        assertEquals(3.0, origin.x, 1e-9); assertEquals(-2.0, origin.y, 1e-9); assertEquals(-5.0, origin.z, 1e-9)
    }

    @Test
    fun applyIncrement_equalsComposingAdjustmentsInTheFrame() {
        val start = AuthoritativePlacement.ofBase(io.github.pennstatecs.geokit.geometry.Affine3.IDENTITY)
            .rotatedAboutPivot(Vector3.ZERO, AuthoritativePlacement.fromDisplayEulerDeg(20.0, 0.0, 0.0))
        val delta = PivotAdjustment(
            Vector3.ZERO, rotation = AuthoritativePlacement.fromDisplayEulerDeg(15.0, 0.0, 0.0),
            translation = Vector3(1.0, 0.0, 0.0),
        )
        val incremental = start.applyIncrement(delta).adjustment
        val expected = start.adjustment.then(delta)
        for (p in listOf(Vector3(1.0, 2.0, 3.0), Vector3(-4.0, 0.5, 9.0))) {
            val a = incremental.applyPoint(p); val b = expected.applyPoint(p)
            assertEquals(b.x, a.x, 1e-9); assertEquals(b.y, a.y, 1e-9); assertEquals(b.z, a.z, 1e-9)
        }
    }

    @Test
    fun withWorkingOrigin_preservesAbsoluteTargetPositions() {
        val bounds = ModelBounds.fromMinMax(43.56f, 132.13f, -72.29f, 52.74f, 137.16f, -64.15f)
        val placement = ModelPlacement(scale = 1.5f, yawDeg = 42f, pitchDeg = 8f, rollDeg = -3f, moveEastM = 2f, moveUpM = 0.5f)
        val original = AuthoritativePlacement.fromLegacy(placement, bounds, 1f)
        val shifted = original.withWorkingOrigin(TargetPosition(1000.0, -2000.0, 55.0))
        for (local in listOf(Vector3(45.0, 133.0, -70.0), Vector3(50.0, 136.0, -66.0))) {
            val a = original.pipeline.toTarget(local)
            val b = shifted.pipeline.toTarget(local)
            assertEquals(a.x, b.x, 1e-6); assertEquals(a.y, b.y, 1e-6); assertEquals(a.z, b.z, 1e-6)
        }
    }

    @Test
    fun withWorkingOrigin_preservesAbsolutePositionsWithNonzeroPivotAndRegistration() {
        // Item 18: the rebasing must be exact for a nonzero pivot, a real rotation + scale and a
        // registration correction, with no silent fallback — and stay exact under repeated rebasing.
        val base = io.github.pennstatecs.geokit.geometry.Affine3.diagonal(-1.4, 1.4, -1.4)
        val adjustment = PivotAdjustment(
            pivot = Vector3(3.0, -1.5, 4.0),
            rotation = AuthoritativePlacement.fromDisplayEulerDeg(33.0, -18.0, 51.0),
            scale = 1.85,
            translation = Vector3(0.6, -1.2, 2.7),
        )
        val correction = RigidTransform3(
            AuthoritativePlacement.fromDisplayEulerDeg(4.0, 0.0, -2.0), Vector3(0.3, -0.1, 0.25),
        )
        val original = AuthoritativePlacement.ofBase(base).withAdjustment(adjustment).withRegistrationCorrection(correction)
        val probes = listOf(Vector3(2.0, 3.0, -1.0), Vector3(-7.0, 0.5, 9.0), Vector3(120.0, -44.0, 60.0))
        val shifted = original.withWorkingOrigin(TargetPosition(500.0, -1500.0, 42.0))
        val shiftedTwice = shifted.withWorkingOrigin(TargetPosition(-3000.0, 800.0, -17.0))
        for (local in probes) {
            val a = original.pipeline.toTarget(local)
            val b = shifted.pipeline.toTarget(local)
            val c = shiftedTwice.pipeline.toTarget(local)
            assertEquals(a.x, b.x, 1e-6); assertEquals(a.y, b.y, 1e-6); assertEquals(a.z, b.z, 1e-6)
            assertEquals(a.x, c.x, 1e-6); assertEquals(a.y, c.y, 1e-6); assertEquals(a.z, c.z, 1e-6)
        }
        // The rebased adjustment keeps the original rotation and scale exactly (translation-only conjugation).
        assertTrue(shifted.adjustment.rotation.isClose(adjustment.rotation, 1e-12))
        assertEquals(adjustment.scale, shifted.adjustment.scale, 1e-12)
    }

    @Test
    fun physicalComposite_isTheAdjustmentAlone() {
        val bounds = ModelBounds.fromCenterHalfExtent(0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f)
        val placement = ModelPlacement(scale = 2f, yawDeg = 30f, moveEastM = 1f, moveNorthM = -2f)
        val ap = AuthoritativePlacement.fromLegacy(placement, bounds, 1f)
        val physical = ap.physicalComposite
        val expected = ap.adjustment.toAffine()
        val (linDiff, transDiff) = physical.maxDifference(expected)
        assertTrue("linear diff $linDiff", linDiff <= 1e-9)
        assertTrue("translation diff $transDiff", transDiff <= 1e-9)
    }

    @Test
    fun registrationCorrection_isAppliedAsAFrameRefinement() {
        val bounds = ModelBounds.fromCenterHalfExtent(0f, 0.5f, 0f, 0.5f, 0.5f, 0.5f)
        val ap = AuthoritativePlacement.fromLegacy(ModelPlacement(), bounds, 1f)
        val correction = RigidTransform3(
            AuthoritativePlacement.fromDisplayEulerDeg(5.0, 0.0, 0.0), Vector3(0.1, 0.0, -0.2),
        )
        val corrected = ap.withRegistrationCorrection(correction)
        // The corrected composite equals the correction applied after the uncorrected composite.
        val local = Vector3(0.2, 0.3, -0.1)
        val viaCorrected = corrected.composite.applyPoint(local)
        val viaManual = correction.applyPoint(ap.composite.applyPoint(local))
        assertEquals(viaManual.x, viaCorrected.x, 1e-9)
        assertEquals(viaManual.y, viaCorrected.y, 1e-9)
        assertEquals(viaManual.z, viaCorrected.z, 1e-9)
    }
}
