package io.github.pennstatecs.geokit.stats

import io.github.pennstatecs.geokit.accuracy.HorizontalCovariance
import kotlin.math.sqrt

/**
 * Online sample covariance of east/north offsets in metres (Welford/Youngs-Cramer update).
 * Inputs must share one fixed local frame. Not thread-safe: callers serialize access.
 * Sample spread describes repeatability, not absolute accuracy or uncertainty of the mean;
 * successive GNSS epochs can be correlated. No sample is stored. Samples are accumulated relative to the first one
 * (shifted data), so large coordinate offsets (projected or ECEF metres) do not cost precision in the spread.
 */
public class RunningHorizontalCovariance {
    public var count: Long = 0L
        private set
    private var originEast = 0.0
    private var originNorth = 0.0
    private var meanEast = 0.0
    private var meanNorth = 0.0
    private var sumEast = 0.0
    private var sumNorth = 0.0
    private var sumCross = 0.0

    /** Adds a finite sample. Rejects overflow without changing the accumulator. */
    public fun push(eastM: Double, northM: Double) {
        require(eastM.isFinite() && northM.isFinite()) { "Sample must be finite" }
        check(count < Long.MAX_VALUE) { "Sample count overflow" }
        val oe = if (count == 0L) eastM else originEast
        val on = if (count == 0L) northM else originNorth
        val e = eastM - oe
        val n = northM - on
        val next = count + 1L
        val de = e - meanEast
        val dn = n - meanNorth
        val me = meanEast + de / next
        val mn = meanNorth + dn / next
        val se = sumEast + de * (e - me)
        val sn = sumNorth + dn * (n - mn)
        val sc = sumCross + de * (n - mn)
        require(e.isFinite() && n.isFinite() && (oe + me).isFinite() && (on + mn).isFinite() &&
            se.isFinite() && sn.isFinite() && sc.isFinite()) { "Covariance accumulator overflow" }
        originEast = oe
        originNorth = on
        meanEast = me
        meanNorth = mn
        sumEast = se
        sumNorth = sn
        sumCross = sc
        count = next
    }

    /** Mean east offset, null before the first sample. */
    public fun meanEastM(): Double? = if (count == 0L) null else originEast + meanEast

    /** Mean north offset, null before the first sample. */
    public fun meanNorthM(): Double? = if (count == 0L) null else originNorth + meanNorth

    /** Bessel-corrected sample covariance, null until at least two samples exist. */
    public fun sampleCovariance(): HorizontalCovariance? {
        if (count < 2) return null
        val divisor = (count - 1).toDouble()
        val e = (sumEast / divisor).coerceAtLeast(0.0)
        val n = (sumNorth / divisor).coerceAtLeast(0.0)
        val bound = sqrt(e) * sqrt(n)
        // Roundoff in the online update can put a rank-one sample just outside the PSD cone.
        val cross = (sumCross / divisor).coerceIn(-bound, bound)
        return HorizontalCovariance(e, n, cross)
    }

    /** Clears all samples. */
    public fun reset() {
        count = 0L
        originEast = 0.0
        originNorth = 0.0
        meanEast = 0.0
        meanNorth = 0.0
        sumEast = 0.0
        sumNorth = 0.0
        sumCross = 0.0
    }
}
