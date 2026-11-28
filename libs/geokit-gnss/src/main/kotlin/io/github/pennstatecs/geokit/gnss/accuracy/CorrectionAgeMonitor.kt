package io.github.pennstatecs.geokit.gnss.accuracy

import io.github.pennstatecs.geokit.gnss.model.RtkStatus

/** Health of a receiver's differential / RTK corrections, from least to most severe ([rank]). */
public enum class CorrectionAgeState(public val rank: Int) {
    /** Corrections fresh enough, or none expected. */
    OK(0),
    /** Correction age above the aging threshold. */
    AGING(1),
    /** Correction age above the stale threshold. */
    STALE(2),
    /**
     * No correction age reported while the solution has no differential corrections (Single / no fix / dead
     * reckoning), after this receiver was seen delivering corrections.
     */
    UNAVAILABLE(3),
}

/**
 * Classifies correction age with hysteresis so a warning does not flicker when the age hovers around a threshold.
 * Receiver-neutral; every threshold is the caller's (no defaults: they are field policy). Single-threaded: call
 * [update] from one coroutine / thread. Time is a monotonic clock in milliseconds supplied by the caller.
 *
 * Raw classification of one applicable fix:
 * - age > [staleS] → [CorrectionAgeState.STALE]
 * - age > [agingS] → [CorrectionAgeState.AGING]
 * - no age while the solution has no differential corrections, after corrections were seen →
 *   [CorrectionAgeState.UNAVAILABLE] (a receiver never seen with corrections is not reported)
 * - otherwise [CorrectionAgeState.OK]. A missing age with an RTK / DGPS solution is OK here: this monitor reports
 *   age, it does not certify freshness (capture admission rejects such epochs separately when fresh corrections are
 *   required).
 *
 * Hysteresis:
 * - a MORE severe state is entered immediately (fail closed: a problem is never hidden or delayed);
 * - a LESS severe state is entered only when the age is at least [marginS] below the threshold it is leaving (capped
 *   at half that threshold, so short thresholds can still clear), or corrections are reported again for UNAVAILABLE,
 *   and that has held continuously for [holdMs].
 *
 * @param agingS aging threshold (s); capped at [staleS].
 * @param staleS stale threshold (s).
 * @param marginS recovery margin below a threshold (s).
 * @param holdMs how long the recovery must hold (ms).
 */
public class CorrectionAgeMonitor(
    agingS: Double,
    public val staleS: Double,
    public val marginS: Double,
    public val holdMs: Long,
) {
    /** Aging threshold; never above [staleS]. */
    public val agingS: Double = agingS.coerceAtMost(staleS)

    /** The current (stabilised) state. */
    public var state: CorrectionAgeState = CorrectionAgeState.OK
        private set

    /**
     * True while [state] is held only by hysteresis: the latest raw age would already be less severe, but has not
     * been clear for long enough yet.
     */
    public var recovering: Boolean = false
        private set

    private var seenCorrections = false
    private var relaxSinceMs: Long? = null

    /** Forgets everything (call when the source or receiver changes). */
    public fun reset() {
        state = CorrectionAgeState.OK
        seenCorrections = false
        relaxSinceMs = null
        recovering = false
    }

    /**
     * @param applicable a live fix from a receiver that can carry corrections; false only clears the current state
     *   (a dropout or reconnect blip) and keeps the knowledge that corrections were seen.
     * @param ageS the fix's correction age (s); null, negative or NaN = not reported.
     * @param nowMs monotonic clock (ms).
     */
    public fun update(applicable: Boolean, ageS: Double?, rtkStatus: RtkStatus, nowMs: Long): CorrectionAgeState {
        if (!applicable) {
            state = CorrectionAgeState.OK; relaxSinceMs = null; recovering = false
            return state
        }
        val age = ageS?.takeIf { it.isFinite() && it >= 0.0 }
        if (age != null) seenCorrections = true
        val raw = classify(age, rtkStatus, agingS, staleS)
        if (raw.rank >= state.rank) {
            state = raw
            relaxSinceMs = null
            recovering = false
            return state
        }
        recovering = true
        val relaxed = classify(age, rtkStatus, agingS - minOf(marginS, agingS / 2), staleS - minOf(marginS, staleS / 2))
        if (relaxed.rank >= state.rank) { relaxSinceMs = null; return state }
        val since = relaxSinceMs ?: nowMs.also { relaxSinceMs = it }
        if (nowMs - since >= holdMs) {
            state = relaxed
            relaxSinceMs = null
            recovering = raw.rank < state.rank
        }
        return state
    }

    private fun classify(age: Double?, rtk: RtkStatus, aging: Double, stale: Double): CorrectionAgeState = when {
        age != null && age > stale -> CorrectionAgeState.STALE
        age != null && age > aging -> CorrectionAgeState.AGING
        age == null && seenCorrections && !rtk.hasCorrections() -> CorrectionAgeState.UNAVAILABLE
        else -> CorrectionAgeState.OK
    }

    private fun RtkStatus.hasCorrections() = this == RtkStatus.FIX || this == RtkStatus.FLOAT || this == RtkStatus.DGPS
}
