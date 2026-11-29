package app.surrealar.ui.openinar

import app.surrealar.ui.openinar.GeoAnchorGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests the pure geospatial-anchor placement gate. This is the guard that fixes the "all models
 * loaded where the user was standing" bug: anchors must not be committed until ARCore's own Earth
 * localization is good enough (or a timeout fallback fires), and must re-anchor when it improves.
 */
class GeoAnchorGateTest {

    // ── decide() ─────────────────────────────────────────────────────────────────────────────

    @Test fun `waits when horizontal accuracy is poor`() {
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(horizontalAccuracyM = 12.0, yawAccuracyDeg = 5.0, trackingElapsedMs = 1_000))
    }

    @Test fun `waits when yaw accuracy is poor even if horizontal is good`() {
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(horizontalAccuracyM = 2.0, yawAccuracyDeg = 30.0, trackingElapsedMs = 1_000))
    }

    @Test fun `places when both horizontal and yaw are within thresholds`() {
        assertEquals(Decision.PLACE_LOCALIZED, GeoAnchorGate.decide(horizontalAccuracyM = 5.0, yawAccuracyDeg = 15.0, trackingElapsedMs = 1_000))
        assertEquals(Decision.PLACE_LOCALIZED, GeoAnchorGate.decide(horizontalAccuracyM = 1.0, yawAccuracyDeg = 3.0, trackingElapsedMs = 0))
    }

    @Test fun `poor accuracy just over the threshold still waits`() {
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(horizontalAccuracyM = 5.01, yawAccuracyDeg = 10.0, trackingElapsedMs = 1_000))
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(horizontalAccuracyM = 4.0, yawAccuracyDeg = 15.01, trackingElapsedMs = 1_000))
    }

    @Test fun `places via timeout fallback when localization never gets good enough`() {
        // No-VPS / rural: accuracy stays poor, but after the timeout we place anyway so models appear.
        assertEquals(Decision.PLACE_TIMEOUT, GeoAnchorGate.decide(horizontalAccuracyM = 18.0, yawAccuracyDeg = 40.0, trackingElapsedMs = GeoAnchorGate.LOCALIZE_TIMEOUT_MS))
    }

    @Test fun `non-finite accuracy waits (until timeout)`() {
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(Double.NaN, Double.NaN, 1_000))
        assertEquals(Decision.PLACE_TIMEOUT, GeoAnchorGate.decide(Double.NaN, Double.NaN, GeoAnchorGate.LOCALIZE_TIMEOUT_MS))
    }

    // ── shouldReanchorOnImprovement() ────────────────────────────────────────────────────────

    @Test fun `re-anchors when accuracy halves and improves by the minimum metres`() {
        // Placed at 12 m (timeout), later reaches 4 m → re-anchor to correct placement.
        assertTrue(GeoAnchorGate.shouldReanchorOnImprovement(accuracyAtCreationM = 12.0, currentAccuracyM = 4.0, cooldownElapsed = true))
    }

    @Test fun `does not re-anchor during cooldown`() {
        assertFalse(GeoAnchorGate.shouldReanchorOnImprovement(12.0, 4.0, cooldownElapsed = false))
    }

    @Test fun `does not re-anchor for a tiny improvement`() {
        // 4 m → 3.5 m: not half, and only 0.5 m better → no churn.
        assertFalse(GeoAnchorGate.shouldReanchorOnImprovement(4.0, 3.5, cooldownElapsed = true))
    }

    @Test fun `does not re-anchor when accuracy is not meaningfully better`() {
        // Halved but only 0.25 m improvement (< 0.3 m min) → skip.
        assertFalse(GeoAnchorGate.shouldReanchorOnImprovement(0.5, 0.25, cooldownElapsed = true))
    }

    @Test fun `re-anchors on an RTK-scale improvement`() {
        // 3.0 → 1.5 m used to be ignored (2 m minimum); with RTK that is exactly the gain that matters.
        assertTrue(GeoAnchorGate.shouldReanchorOnImprovement(3.0, 1.5, cooldownElapsed = true))
    }

    @Test fun `does not re-anchor when accuracy got worse`() {
        assertFalse(GeoAnchorGate.shouldReanchorOnImprovement(4.0, 9.0, cooldownElapsed = true))
    }

    // ── RTK profile ──────────────────────────────────────────────────────────────────────────

    @Test fun `RTK profile only for an external receiver in FIX or FLOAT`() {
        assertEquals(GeoAnchorGate.Profile.RTK, GeoAnchorGate.profileFor(isExternal = true, rtkFixOrFloat = true))
        assertEquals(GeoAnchorGate.Profile.STANDARD, GeoAnchorGate.profileFor(isExternal = true, rtkFixOrFloat = false))
        assertEquals(GeoAnchorGate.Profile.STANDARD, GeoAnchorGate.profileFor(isExternal = false, rtkFixOrFloat = true))
    }

    @Test fun `RTK profile waits for a 5 degree heading that STANDARD would accept`() {
        assertEquals(Decision.PLACE_LOCALIZED, GeoAnchorGate.decide(2.0, 10.0, 1_000, GeoAnchorGate.Profile.STANDARD))
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(2.0, 10.0, 1_000, GeoAnchorGate.Profile.RTK))
        assertEquals(Decision.PLACE_LOCALIZED, GeoAnchorGate.decide(2.0, 4.0, 1_000, GeoAnchorGate.Profile.RTK))
    }

    @Test fun `RTK profile waits longer before the timeout fallback`() {
        assertEquals(Decision.WAIT, GeoAnchorGate.decide(8.0, 20.0, 30_000, GeoAnchorGate.Profile.RTK))
        assertEquals(Decision.PLACE_TIMEOUT, GeoAnchorGate.decide(8.0, 20.0, 45_000, GeoAnchorGate.Profile.RTK))
    }

    // ── Heading re-anchor ────────────────────────────────────────────────────────────────────

    @Test fun `re-anchors when heading accuracy halves even if horizontal is unchanged`() {
        assertEquals(GeoAnchorGate.ReanchorReason.HEADING,
            GeoAnchorGate.reanchorReason(1.0, 1.0, cooldownElapsed = true, yawAtCreationDeg = 12.0, currentYawDeg = 4.0))
    }

    @Test fun `small heading gains do not re-anchor`() {
        assertNull(GeoAnchorGate.reanchorReason(1.0, 1.0, true, yawAtCreationDeg = 3.0, currentYawDeg = 1.5))   // only 1.5°
        assertNull(GeoAnchorGate.reanchorReason(1.0, 1.0, false, yawAtCreationDeg = 12.0, currentYawDeg = 4.0)) // cooldown
    }

    @Test fun `no VPS stops waiting for horizontal accuracy but still waits for heading`() {
        val p = GeoAnchorGate.Profile.STANDARD
        // ±10 m (never reaches 5 m without VPS) but heading good → place now, not after 25 s.
        assertEquals(GeoAnchorGate.Decision.PLACE_NO_VPS, GeoAnchorGate.decide(10.0, 7.0, 2_000, p, vpsAvailable = false))
        // Heading still 60° off early on → wait …
        assertEquals(GeoAnchorGate.Decision.WAIT, GeoAnchorGate.decide(10.0, 60.0, 2_000, p, vpsAvailable = false))
        // … but only up to the short no-VPS cap.
        assertEquals(GeoAnchorGate.Decision.PLACE_NO_VPS,
            GeoAnchorGate.decide(10.0, 60.0, GeoAnchorGate.NO_VPS_TIMEOUT_MS, p, vpsAvailable = false))
        // Good accuracy everywhere still counts as localized.
        assertEquals(GeoAnchorGate.Decision.PLACE_LOCALIZED, GeoAnchorGate.decide(1.0, 3.0, 0, p, vpsAvailable = false))
        // VPS available or unknown → the normal gate (wait for horizontal).
        assertEquals(GeoAnchorGate.Decision.WAIT, GeoAnchorGate.decide(10.0, 7.0, 2_000, p, vpsAvailable = true))
        assertEquals(GeoAnchorGate.Decision.WAIT, GeoAnchorGate.decide(10.0, 7.0, 2_000, p, vpsAvailable = null))
        // RTK profile's tighter heading applies without VPS too.
        assertEquals(GeoAnchorGate.Decision.WAIT,
            GeoAnchorGate.decide(10.0, 7.0, 2_000, GeoAnchorGate.Profile.RTK, vpsAvailable = false))
    }

    // ── invalid accuracies (regression: negative values used to pass every gate) ──────────────

    private val invalid = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0)

    @Test fun `invalid accuracy never counts as localized`() {
        for (bad in invalid) {
            assertEquals("h=$bad", Decision.WAIT, GeoAnchorGate.decide(bad, 3.0, 1_000))
            assertEquals("yaw=$bad", Decision.WAIT, GeoAnchorGate.decide(1.0, bad, 1_000))
            assertEquals("rtk yaw=$bad", Decision.WAIT, GeoAnchorGate.decide(1.0, bad, 1_000, GeoAnchorGate.Profile.RTK))
            // Without VPS, an invalid heading must not count as "heading good" before the cap.
            assertEquals("noVps yaw=$bad", Decision.WAIT, GeoAnchorGate.decide(10.0, bad, 2_000, vpsAvailable = false))
        }
        // The timeout fallback is unchanged (it never claims localization).
        assertEquals(Decision.PLACE_TIMEOUT, GeoAnchorGate.decide(-1.0, -1.0, GeoAnchorGate.LOCALIZE_TIMEOUT_MS))
    }

    @Test fun `invalid accuracy never triggers a re-anchor`() {
        for (bad in invalid) {
            assertNull("cur h=$bad", GeoAnchorGate.reanchorReason(3.0, bad, cooldownElapsed = true))
            assertNull("created h=$bad", GeoAnchorGate.reanchorReason(bad, 0.5, cooldownElapsed = true))
            assertNull("cur yaw=$bad", GeoAnchorGate.reanchorReason(3.0, 3.0, true, yawAtCreationDeg = 20.0, currentYawDeg = bad))
            assertNull("created yaw=$bad", GeoAnchorGate.reanchorReason(3.0, 3.0, true, yawAtCreationDeg = bad, currentYawDeg = 2.0))
        }
        assertNull(GeoAnchorGate.reanchorReason(-2.0, -5.0, cooldownElapsed = true))
        assertNull(GeoAnchorGate.reanchorReason(3.0, 3.0, true, yawAtCreationDeg = -2.0, currentYawDeg = -10.0))
    }
}
