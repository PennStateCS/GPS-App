package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.hypot

/** Numerical comparison in one common ENU frame, not physical survey accuracy. */
public object ResidualComparison {
    /** Spatial distance between two ENU points or signed residual vectors. */
    public fun distanceM(a: CalibrationPoint, b: CalibrationPoint): Double =
        hypot(hypot(a.eastM-b.eastM,a.northM-b.northM),a.upM-b.upM)

    /** Comparison result: the maximum spatial difference between matched residual vectors and the
     *  number of points compared. */
    public data class Difference(val maximumDifferenceM: Double, val count: Int)

    /** Match signed residual vectors by unique control ID; reject mismatched sets. */
    public fun compare(expected: ResidualReport, actual: ResidualReport): Difference {
        val byId = expected.residuals.associateBy { it.id }
        require(byId.size == expected.residuals.size &&
            actual.residuals.size == byId.size &&
            actual.residuals.map { it.id }.toSet() == byId.keys) { "Residual IDs changed" }
        var max = 0.0
        for (r in actual.residuals) {
            max = maxOf(max,distanceM(r.delta,requireNotNull(byId[r.id]).delta))
        }
        return Difference(max,actual.residuals.size)
    }
}
