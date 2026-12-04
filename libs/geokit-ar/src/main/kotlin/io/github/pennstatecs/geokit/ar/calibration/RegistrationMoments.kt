package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.confidenceEllipsoid
import kotlin.math.hypot

internal fun registrationWeights(points: List<ControlPoint>): DoubleArray {
    require(points.isNotEmpty() && points.map { it.id }.toSet().size == points.size)
    val max = points.maxOf { it.weight }
    return DoubleArray(points.size) { points[it].weight / max }.also { weights ->
        require(weights.all { it > 0 }) { "Unrepresentable weight ratio" }
    }
}

/** Subtract a nearby origin before averaging. Keep the small offsets for the rotation and scale fits. */
internal class CenteredControls(points: List<ControlPoint>, weights: DoubleArray, select: (ControlPoint) -> CalibrationPoint) {
    val center: DoubleArray
    val offsets: List<DoubleArray>
    val radius: Double
    val unit: List<DoubleArray>

    init {
        val origin = select(points.first())
        val relative = points.map {
            val p = select(it)
            doubleArrayOf(p.eastM - origin.eastM, p.northM - origin.northM, p.upM - origin.upM)
        }
        val total = weights.sum()
        val mean = DoubleArray(3) { k -> relative.indices.sumOf { weights[it] / total * relative[it][k] } }
        center = doubleArrayOf(origin.eastM + mean[0], origin.northM + mean[1], origin.upM + mean[2])
        offsets = relative.map { p -> DoubleArray(3) { p[it] - mean[it] } }
        radius = offsets.maxOf { hypot(hypot(it[0], it[1]), it[2]) }
        require(radius.isFinite()) { "Control coordinates overflow" }
        requireGeometry(radius > 0) { "Coincident control points" }
        unit = offsets.map { p -> DoubleArray(3) { p[it] / radius } }
        fun m(i: Int, j: Int) = unit.indices.sumOf { weights[it] / total * unit[it][i] * unit[it][j] }
        val axes = CartesianCovariance(m(0,0), m(1,1), m(2,2), m(0,1), m(0,2), m(1,2))
            .confidenceEllipsoid(0.5).semiAxesM()
        requireGeometry(axes[0] > 0 && axes[1] > 1e-10 * axes[0]) { "Collinear or nearly collinear controls" }
    }
}

internal fun crossCovariance(x: List<DoubleArray>, y: List<DoubleArray>, weights: DoubleArray): DoubleArray {
    val total = weights.sum()
    return DoubleArray(9) { k -> x.indices.sumOf { weights[it] / total * x[it][k / 3] * y[it][k % 3] } }
}
