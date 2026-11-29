package io.github.pennstatecs.geokit.grid

import kotlin.math.abs
import kotlin.math.ln
import java.util.Collections

/**
 * "Nice number" metric grid spacings and their selection. The sequence and the selection rule are the ones
 * SurReal AR's survey map grid has always used; callers choose the target spacing (e.g. from the map scale)
 * and how many steps finer or coarser a mode is.
 */
public object GridSpacing {

    /** Nice metric spacings in metres, smallest → largest: 0.5, 1, 2, 5, 10, … 5000. */
    public val NICE_SPACINGS_M: List<Double> = Collections.unmodifiableList(listOf(
        0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0,
    ))

    /**
     * The nice spacing closest in ratio (|ln(s / desired)|) to [desiredM], clamped to the ends of
     * [NICE_SPACINGS_M]. A non-positive or NaN [desiredM] gives the smallest spacing; ties go to the
     * smaller spacing.
     */
    public fun nearest(desiredM: Double): Double {
        if (desiredM <= 0.0 || desiredM.isNaN()) return NICE_SPACINGS_M.first()
        if (desiredM >= NICE_SPACINGS_M.last()) return NICE_SPACINGS_M.last()
        if (desiredM <= NICE_SPACINGS_M.first()) return NICE_SPACINGS_M.first()
        return NICE_SPACINGS_M.minByOrNull { abs(ln(it / desiredM)) } ?: NICE_SPACINGS_M.first()
    }

    /** Index in [NICE_SPACINGS_M] of the spacing nearest (absolute difference) to [spacingM]; ties → smaller. */
    public fun indexOf(spacingM: Double): Int {
        if (spacingM >= NICE_SPACINGS_M.last()) return NICE_SPACINGS_M.lastIndex
        if (spacingM <= NICE_SPACINGS_M.first() || spacingM.isNaN()) return 0
        var best = 0
        var bestDiff = Double.MAX_VALUE
        for (i in NICE_SPACINGS_M.indices) {
            val diff = abs(NICE_SPACINGS_M[i] - spacingM)
            if (diff < bestDiff) { bestDiff = diff; best = i }
        }
        return best
    }

    /**
     * The nice spacing [steps] places away from the one nearest [spacingM] (negative = finer, positive =
     * coarser), clamped to the ends of the sequence.
     */
    public fun step(spacingM: Double, steps: Int): Double =
        NICE_SPACINGS_M[(indexOf(spacingM).toLong() + steps.toLong()).coerceIn(0L, NICE_SPACINGS_M.lastIndex.toLong()).toInt()]

    /** The smallest nice spacing strictly larger than [spacingM], or null when none is. */
    public fun nextCoarser(spacingM: Double): Double? = NICE_SPACINGS_M.firstOrNull { it > spacingM }
}
