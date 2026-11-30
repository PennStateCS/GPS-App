package app.surrealar.gnss.status

import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeState

import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeMonitor
import io.github.pennstatecs.geokit.gnss.model.RtkStatus

/**
 * The app's correction-health stabiliser for the compact toolbar: geokit-gnss's [CorrectionAgeMonitor] (the
 * classification and hysteresis mechanism) with SurReal AR's field-tuned values. Pure and single-threaded (the toolbar
 * pipeline calls it from one coroutine); time is a monotonic clock passed in.
 *
 * Thresholds (see docs/gnss-toolbar.md): stale = Home's [GnssStatusInterpreter.STALE_CORRECTION_S] (15 s); aging = the
 * capture policy's `maxDiffAgeSec` (capture stops accepting fixes above it); recovery margin [DEFAULT_MARGIN_S] held
 * for [DEFAULT_HOLD_MS]. Labels, colours and warning precedence stay in the app (GnssStatusInterpreter, toolbar).
 *
 * [reset] forgets everything: call it when the source or receiver changes. An update with `applicable = false` only
 * clears the current warning (nothing to warn about without a live external fix) and keeps "corrections were seen".
 */
class CorrectionHealthTracker(
    agingS: Double,
    staleS: Double = GnssStatusInterpreter.STALE_CORRECTION_S,
    marginS: Double = DEFAULT_MARGIN_S,
    holdMs: Long = DEFAULT_HOLD_MS,
) {
    private val monitor = CorrectionAgeMonitor(agingS, staleS, marginS, holdMs)

    /** Aging threshold; never above [staleS] (aging then never shows separately). */
    val agingS: Double get() = monitor.agingS
    val staleS: Double get() = monitor.staleS
    val marginS: Double get() = monitor.marginS
    val holdMs: Long get() = monitor.holdMs

    val current: CorrectionAgeState get() = monitor.state

    /** See [CorrectionAgeMonitor.recovering]: UIs showing the live age next to the warning say "recovering". */
    val recovering: Boolean get() = monitor.recovering

    fun reset() = monitor.reset()

    /**
     * @param applicable a live fix from an external receiver (not device GNSS, not replay, not a stale/lost display)
     * @param ageS the fix's correction age (s); null / negative / NaN = not reported
     */
    fun update(applicable: Boolean, ageS: Double?, rtkStatus: RtkStatus, nowMs: Long): CorrectionAgeState =
        monitor.update(applicable, ageS, rtkStatus, nowMs)

    companion object {
        /** A warning clears only once the age is this far (s) below the threshold. */
        const val DEFAULT_MARGIN_S = 2.0
        /** …continuously for this long. */
        const val DEFAULT_HOLD_MS = 3_000L
    }
}
