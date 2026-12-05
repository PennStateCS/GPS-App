package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ResolvedModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Milestone B: pins the durable [CanonicalPlacement] representation.
 *
 * The parity test proves the **production** path [AuthoritativePlacement.fromCanonical] ∘
 * [CanonicalPlacement.fromResolved] reproduces the live renderer composition
 * ([ResolvedModelTransform.correctionMatrix]) over the same fixture grid as ModelTransformGoldenTest —
 * so persisting the quaternion representation and rebuilding the renderer matrix from it (instead of from
 * the scalar Euler fields) is provably behaviour-preserving, including the operator scale moved out of
 * renderer normalisation. The remaining tests pin the move increment (exact legacy `ModelPlacement +
 * ModelMove` semantics, via proper rotation), the durable column round-trip (including quaternion
 * sign-equivalence and invalid-input rejection), Euler-for-display, and validation.
 *
 * Pure JVM: [ResolvedModelTransform.correctionMatrix] and the GeoKit maths are Android-free.
 */
class CanonicalPlacementTest {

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

    private fun fromCanonical(p: ModelPlacement, model: Model, coordScale: Float) =
        AuthoritativePlacement.fromCanonical(
            CanonicalPlacement.fromResolved(p), model.bounds, coordScale,
            p.placementOrigin, Vec3(p.originOffsetXM, p.originOffsetYM, p.originOffsetZM), p.verticalOffsetM,
            model.maxHalfExtent,
        )

    @Test
    fun fromCanonical_reproducesTheRendererCorrection() {
        var compared = 0
        var maxRelErr = 0.0
        for (model in models) for ((placement, coordScale) in placements) {
            val expected = ResolvedModelTransform(model.bounds, placement, coordScale, model.maxHalfExtent).correctionMatrix()
            val actual = fromCanonical(placement, model, coordScale).rendererColumnMajor()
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
        println("CanonicalPlacement parity: $compared placements, max relative error = $maxRelErr")
    }

    @Test
    fun applyMove_reproducesLegacyMovePlusRender() {
        val moves = listOf(
            ModelMove(eastM = 1.5f, northM = -2.25f, upM = 0.4f),
            ModelMove(yawDeg = 37f),
            ModelMove(eastM = -3f, northM = 5f, upM = -1f, yawDeg = -112.5f),
            ModelMove(), // zero move is a no-op
        )
        var compared = 0
        for (model in listOf(models[0], models[1])) for ((placement, coordScale) in placements.take(60)) for (move in moves) {
            // applyMove on the canonical state must equal resolving the legacy `placement + move` and
            // rendering it — a transformed-point/matrix comparison, not a field comparison.
            val moved = CanonicalPlacement.fromResolved(placement).applyMove(move)
            val actual = AuthoritativePlacement.fromCanonical(
                moved, model.bounds, coordScale,
                placement.placementOrigin, Vec3(placement.originOffsetXM, placement.originOffsetYM, placement.originOffsetZM),
                placement.verticalOffsetM, model.maxHalfExtent,
            ).rendererColumnMajor()
            val expected = ResolvedModelTransform(model.bounds, placement + move, coordScale, model.maxHalfExtent).correctionMatrix()
            for (i in 0 until 16) {
                val scale = maxOf(1.0, abs(expected[i].toDouble()))
                assertTrue(
                    "element $i of $placement + $move: expected=${expected[i]} actual=${actual[i]}",
                    abs(expected[i].toDouble() - actual[i].toDouble()) / scale <= 1e-3,
                )
            }
            compared++
        }
        assertTrue(compared > 100)
    }

    @Test
    fun applyMove_composesProperRotationsNotEulerAccumulation() {
        // Two 170° yaw steps must land at 340° (≡ −20°), composed as proper rotations.
        val once = CanonicalPlacement.IDENTITY.applyMove(ModelMove(yawDeg = 170f))
        val twice = once.applyMove(ModelMove(yawDeg = 170f))
        val expected = AuthoritativePlacement.fromDisplayEulerDeg(340.0, 0.0, 0.0)
        assertTrue(twice.rotation.isClose(expected, 1e-9))
        // Zero move returns the same instance-equal placement.
        assertEquals(once, once.applyMove(ModelMove()))
    }

    @Test
    fun columns_roundTripThroughTheDurableFields() {
        for (yaw in angles) for (pitch in listOf(0f, 48f, -73f)) for (roll in listOf(0f, 25f, -61f)) {
            val start = CanonicalPlacement.of(
                AuthoritativePlacement.fromDisplayEulerDeg(yaw.toDouble(), pitch.toDouble(), roll.toDouble()),
                scale = 1.3, translation = Vector3(0.7, -1.1, 2.4),
            )
            val c = start.toColumns()
            val back = CanonicalPlacement.fromColumns(
                c.quatW, c.quatX, c.quatY, c.quatZ, c.scale, c.eastUpSouthXM, c.eastUpSouthYM, c.eastUpSouthZM,
            )!!
            // A quaternion is defined up to normalisation, so fromColumns re-normalises and the rotation
            // round-trips to within rounding (isClose), not necessarily bit-for-bit; scale and translation
            // are stored verbatim and must match exactly.
            assertTrue(start.rotation.isClose(back.rotation, 1e-12))
            assertEquals(start.scale, back.scale, 0.0)
            assertEquals(start.translation, back.translation)
        }
    }

    @Test
    fun fromColumns_acceptsSignEquivalentQuaternionAndRejectsInvalid() {
        val r = AuthoritativePlacement.fromDisplayEulerDeg(42.0, -8.0, 15.0)
        // q and −q are the same rotation; both must read back equal (Rotation3 canonicalises the sign).
        val neg = CanonicalPlacement.fromColumns(-r.w, -r.x, -r.y, -r.z, 1.0, 0.0, 0.0, 0.0)!!
        assertTrue(neg.rotation.isClose(r, 1e-12))
        // Any missing field → not set → null (inherit the model default).
        assertNull(CanonicalPlacement.fromColumns(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, null))
        // A zero-norm quaternion, a non-positive scale and a non-finite translation are all rejected.
        assertNull(CanonicalPlacement.fromColumns(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0))
        assertNull(CanonicalPlacement.fromColumns(1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertNull(CanonicalPlacement.fromColumns(1.0, 0.0, 0.0, 0.0, -2.0, 0.0, 0.0, 0.0))
        assertNull(CanonicalPlacement.fromColumns(1.0, 0.0, 0.0, 0.0, 1.0, Double.NaN, 0.0, 0.0))
    }

    @Test
    fun displayEuler_roundTripsThroughTheQuaternion() {
        for (yaw in angles) for (pitch in listOf(0f, 33f, -57f)) for (roll in listOf(0f, 12f, -80f)) {
            val placement = CanonicalPlacement.fromResolved(ModelPlacement(yawDeg = yaw, pitchDeg = pitch, rollDeg = roll))
            val (y, p, r) = placement.displayEulerDeg()
            val rebuilt = AuthoritativePlacement.fromDisplayEulerDeg(y, p, r)
            assertTrue("yaw=$yaw pitch=$pitch roll=$roll", placement.rotation.isClose(rebuilt, 1e-9))
        }
    }

    @Test
    fun of_rejectsNonPositiveScaleAndNonFiniteTranslation() {
        val r = Rotation3.IDENTITY
        runCatching { CanonicalPlacement.of(r, 0.0, Vector3.ZERO) }.let { assertTrue(it.isFailure) }
        runCatching { CanonicalPlacement.of(r, -1.0, Vector3.ZERO) }.let { assertTrue(it.isFailure) }
        runCatching { CanonicalPlacement.of(r, Double.POSITIVE_INFINITY, Vector3.ZERO) }.let { assertTrue(it.isFailure) }
    }

    // ── §9: readColumns distinguishes absent / incomplete / invalid / present ──────────────────────

    @Test
    fun readColumns_distinguishesAbsentIncompleteInvalidPresent() {
        // Absent: none of the eight columns set (never written → inherit the model default).
        assertTrue(CanonicalPlacement.readColumns(null, null, null, null, null, null, null, null)
            is CanonicalPlacement.ColumnState.Absent)
        // Incomplete: a torn write — some set, some null. Counts the present columns.
        val inc = CanonicalPlacement.readColumns(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, null)
        assertTrue(inc is CanonicalPlacement.ColumnState.Incomplete)
        assertEquals(7, (inc as CanonicalPlacement.ColumnState.Incomplete).presentCount)
        // Invalid: all set but not a usable similarity — zero-norm quaternion, non-positive scale,
        // non-finite translation. None may become a valid-looking placement.
        assertTrue(CanonicalPlacement.readColumns(0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0)
            is CanonicalPlacement.ColumnState.Invalid)
        assertTrue(CanonicalPlacement.readColumns(1.0, 0.0, 0.0, 0.0, -1.0, 0.0, 0.0, 0.0)
            is CanonicalPlacement.ColumnState.Invalid)
        assertTrue(CanonicalPlacement.readColumns(1.0, 0.0, 0.0, 0.0, 1.0, Double.NaN, 0.0, 0.0)
            is CanonicalPlacement.ColumnState.Invalid)
        // Present: a valid similarity.
        val pres = CanonicalPlacement.readColumns(1.0, 0.0, 0.0, 0.0, 1.25, 0.1, -0.75, -0.2)
        assertTrue(pres is CanonicalPlacement.ColumnState.Present)
        assertEquals(1.25, (pres as CanonicalPlacement.ColumnState.Present).placement.scale, 0.0)
    }

    // ── §8: canonical precision — repeated small moves and near-gimbal-lock ────────────────────────

    @Test
    fun applyMove_repeatedMillimetreMoves_accumulateExactly() {
        // 100 successive 1 mm east steps equal one 100 mm move: the EUS translation accumulates in Double
        // without the drift a Float scalar `moveEastM += …` would show.
        var acc = CanonicalPlacement.IDENTITY
        repeat(100) { acc = acc.applyMove(ModelMove(eastM = 0.001f)) }
        // The step is a Float, so its own value is 0.001f.toDouble(); the invariant is that 100 of them
        // accumulate in Double with no rounding beyond that single input quantization — i.e. exactly the
        // Double sum, not a Float running total (which would drift off by ~1e-7 after 100 adds).
        assertEquals(100.0 * 0.001f.toDouble(), acc.translation.x, 1e-12)
        assertEquals(0.1, acc.translation.x, 1e-6)
    }

    @Test
    fun nearGimbalLock_pitch90_composesProperRotation() {
        // Pitch 90° is the Euler Y-X-Z gimbal-lock seam. Composing a yaw step keeps a proper unit
        // quaternion (Ry(45)·Ry(30)·Rx(90) = Ry(75)·Rx(90)); no NaN from any Euler detour.
        val p = CanonicalPlacement.fromResolved(ModelPlacement(yawDeg = 30f, pitchDeg = 90f))
        val moved = p.applyMove(ModelMove(yawDeg = 45f))
        assertTrue(moved.rotation.isClose(AuthoritativePlacement.fromDisplayEulerDeg(75.0, 90.0, 0.0), 1e-9))
    }
}
