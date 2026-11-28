package io.github.pennstatecs.geokit.ar.ground

import kotlin.math.abs

/**
 * Steadies a ground height that is re-chosen every update (e.g. the floor picked from a changing set of detected
 * planes), so content snapped to it does not jump when the plane set flickers or two surfaces trade places.
 *
 * - The first known height is taken at once.
 * - Changes within [deadbandM] of the held height are ignored (plane refinement jitter).
 * - A larger change, or the height becoming unknown (null), is adopted only after the new value has held — within
 *   [deadbandM] of itself — for [stableUpdates] consecutive updates. A candidate that wanders or flips back restarts
 *   the count. [reset] forgets everything.
 *
 * The stabilisation counts **updates, not time**: at 30 updates/s, 15 updates is 0.5 s, but at 60 updates/s it is
 * 0.25 s, and a caller that skips updates (e.g. off-screen content) stabilises more slowly. Choose [stableUpdates]
 * for the caller's update rate. Not thread-safe: call from one thread (typically the render thread).
 *
 * @param deadbandM changes up to this (metres) are ignored; >= 0.
 * @param stableUpdates consecutive updates a new value must hold before it is adopted; >= 1.
 */
public class GroundHeightHysteresis(
    private val deadbandM: Float,
    private val stableUpdates: Int,
) {
    init {
        require(deadbandM >= 0f) { "deadbandM must be >= 0" }
        require(stableUpdates >= 1) { "stableUpdates must be >= 1" }
    }

    private var hasHeld = false
    private var held: Float? = null
    private var candidate: Float? = null
    private var hasCandidate = false
    private var candidateFrames = 0

    /** The height currently in use (null = unknown). */
    public val value: Float? get() = held

    /** Feeds this update's raw height (null = unknown); returns the height to use. */
    public fun update(raw: Float?): Float? {
        if (!hasHeld) {
            if (raw == null) return null      // nothing known yet: nothing to hold
            commit(raw)
            return held
        }
        if (close(raw, held)) {
            clearCandidate()
            return held
        }
        if (hasCandidate && close(raw, candidate)) {
            candidateFrames++
        } else {
            candidate = raw
            hasCandidate = true
            candidateFrames = 1
        }
        if (candidateFrames >= stableUpdates) commit(raw)
        return held
    }

    public fun reset() {
        hasHeld = false
        held = null
        clearCandidate()
    }

    private fun commit(v: Float?) {
        hasHeld = v != null
        held = v
        clearCandidate()
    }

    private fun clearCandidate() {
        candidate = null
        hasCandidate = false
        candidateFrames = 0
    }

    private fun close(a: Float?, b: Float?): Boolean =
        if (a == null || b == null) a == null && b == null else abs(a - b) <= deadbandM
}
