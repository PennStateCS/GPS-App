package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.SurveyUncertainty
import io.github.pennstatecs.geokit.accuracy.confidenceEllipsoid
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import kotlin.math.*

/**
 * Rotational observability in target-frame Cartesian axes. Lever arms are square roots of
 * eigenvalues of the weighted inertia tensor divided by total weight (metres).
 * The weakest axis is unsigned and null when the smallest eigenvalue is repeated to
 * numerical tolerance. These are geometry diagnostics, not field acceptance thresholds.
 */
public class RigidRotationGeometry internal constructor(
    arms: DoubleArray, axis: DoubleArray?,
) {
    private val values = arms.copyOf()
    private val weakest = axis?.copyOf()
    public val weakestRotationLeverArmM: Double get() = values[0]
    public val strongestRotationLeverArmM: Double get() = values[2]
    /** Ratio of weakest to strongest RMS lever arm; dimensionless, zero for coincident controls. */
    public val leverArmRatio: Double get() = if (values[2] == 0.0) 0.0 else values[0] / values[2]
    /** Ascending order. Squaring these gives the normalized inertia eigenvalues in m². */
    public fun principalLeverArmsM(): DoubleArray = values.copyOf()
    /** Target-frame unit direction, sign arbitrary; null for a non-unique weakest axis. */
    public fun weakestRotationAxis(): DoubleArray? = weakest?.copyOf()
}

/**
 * First-order six-parameter rigid-fit covariance, conditional on exact source controls and
 * independent isotropic target errors. Parameter order: translation E,N,U in metres, then
 * local rotation vector X,Y,Z in radians in the target frame. Rotation is left-multiplicative:
 * R(delta) = exp([delta]×) Rhat. Covariance entries have mixed m², rad² and m·rad units.
 *
 * Internally translation is the target position of [centroid], the weighted source centroid.
 * Prediction uses this centred form rather than subtracting large origin covariance terms.
 * Systematic errors, AR drift, uncertain source controls and nonlinear error terms are excluded.
 */
public class RigidCalibrationUncertainty internal constructor(
    public val transform: RigidTransform3D,
    public val centroid: CalibrationPoint,
    public val geometry: RigidRotationGeometry,
    public val degreesOfFreedom: Int,
    centredCovariance: DoubleArray,
) {
    private val covariance = centredCovariance.copyOf()
    private val rotation = transform.rotation()
    public val weakestRotationLeverArmM: Double get() = geometry.weakestRotationLeverArmM

    /** Row-major 6×6 covariance at the weighted source centroid. */
    public fun centredParameterCovariance(): DoubleArray = covariance.copyOf()

    /** Row-major 6×6 covariance for translation at the source origin and local rotation.
     * dt = ds + [Rhat c]× dtheta. This is a first-order change of parameter coordinates,
     * not an exact nonlinear probability transformation.
     * Throws IllegalStateException if the origin covariance cannot be represented.
     */
    public fun parameterCovariance(): DoubleArray {
        val m = Array(6) { i -> DoubleArray(6) { j -> if (i == j) 1.0 else 0.0 } }
        val q = rotate(rotation, vector(centroid))
        val skew = arrayOf(doubleArrayOf(0.0,-q[2],q[1]),
            doubleArrayOf(q[2],0.0,-q[0]),doubleArrayOf(-q[1],q[0],0.0))
        for (i in 0..2) for (j in 0..2) m[i][j+3] = skew[i][j]
        return sandwich(m,covariance)
    }

    /** Parameter-only prediction covariance at an arbitrary source point, in target m². */
    public fun propagated(point: CalibrationPoint): CartesianCovariance {
        val q = rotate(rotation, difference(point,centroid))
        val a = sandwich(jacobian(q),covariance)
        return cartesian(a)
    }

    /** Adds independent source-coordinate covariance rotated to the target frame.
     * Do not use for a source measurement correlated with the fitted parameters.
     */
    public fun propagatedWithIndependentPoint(point: CalibrationPoint, source: CartesianCovariance): CartesianCovariance =
        SurveyUncertainty.independentSum(propagated(point),source.transform(rotation))
}

/** Opt-in rigid calibration diagnostics. No live AR or receiver integration. */
public object RigidCalibrationDiagnostics {
    /**
     * Fit and estimate covariance using the validated weighted QR solver.
     * Absolute weights are inverse variances per target coordinate; relative weights estimate
     * common variance from residuals with 3n−6 degrees of freedom. Null if no redundancy.
     * Invalid geometry follows RigidCalibration.fit's rejection contract.
     */
    public fun uncertainty(points: List<ControlPoint>, absoluteWeights: Boolean): RigidCalibrationUncertainty? {
        val fit = RigidCalibration.fit(points)
        val maxWeight = points.maxOf { it.weight }
        val w = DoubleArray(points.size) { points[it].weight/maxWeight }
        val total = w.sum()
        val origin = points.first().source
        val offsets = points.map { difference(it.source,origin) }
        val mean = DoubleArray(3) { k -> offsets.indices.sumOf { i -> (w[i]/total)*offsets[i][k] } }
        val o = vector(origin)
        val c = CalibrationPoint(o[0]+mean[0],o[1]+mean[1],o[2]+mean[2])
        val r = fit.transform.rotation()
        // Use the same representable centroid for the design and public prediction coordinates.
        val q = points.map { rotate(r,difference(it.source,c)) }
        val rows = ArrayList<DoubleArray>(3*points.size)
        val observations = ArrayList<Double>(3*points.size)
        val weights = ArrayList<Double>(3*points.size)
        for (i in points.indices) {
            rows.addAll(jacobian(q[i]))
            val d = fit.fitResiduals.residuals[i].delta
            observations.add(d.eastM); observations.add(d.northM); observations.add(d.upM)
            repeat(3) { weights.add(points[i].weight) }
        }
        val ls = WeightedLeastSquares.solve(rows.toTypedArray(), observations.toDoubleArray(), weights.toDoubleArray())
        // The residual variance is that of the actual nonlinear fit, not the residuals after
        // solving a second linear correction. Normalize weights before the norm to avoid overflow.
        val covariance = if (absoluteWeights) ls.knownVarianceCovariance() else {
            if (ls.degreesOfFreedom <= 0) return null
            // Obtain inverse information with normalized weights so absolute weight scale cancels.
            val normalized = DoubleArray(weights.size) { weights[it]/maxWeight }
            val inv = WeightedLeastSquares.solve(rows.toTypedArray(), DoubleArray(rows.size), normalized).knownVarianceCovariance()
            val sigma = observations.indices.fold(0.0) { h,i -> hypot(h, sqrt(normalized[i])*observations[i]) } /
                sqrt(ls.degreesOfFreedom.toDouble())
            DoubleArray(36) { i -> (inv[i]*sigma)*sigma }.also {
                check(it.all(Double::isFinite)) { "Rigid parameter covariance is not representable" }
            }
        }
        return RigidCalibrationUncertainty(fit.transform,c,rotationGeometry(q,w,total),ls.degreesOfFreedom,covariance)
    }
}

private fun vector(p: CalibrationPoint) = doubleArrayOf(p.eastM,p.northM,p.upM)
private fun difference(a: CalibrationPoint,b: CalibrationPoint) =
    doubleArrayOf(a.eastM-b.eastM,a.northM-b.northM,a.upM-b.upM).also { require(it.all(Double::isFinite)) }
private fun rotate(r: DoubleArray,v: DoubleArray) =
    DoubleArray(3) { i -> (0..2).sumOf { j -> r[3*i+j]*v[j] } }.also { require(it.all(Double::isFinite)) }
private fun jacobian(q: DoubleArray) = arrayOf(
    doubleArrayOf(1.0,0.0,0.0,0.0,q[2],-q[1]),
    doubleArrayOf(0.0,1.0,0.0,-q[2],0.0,q[0]),
    doubleArrayOf(0.0,0.0,1.0,q[1],-q[0],0.0),
)

/** Symmetric J C Jᵀ. Reject overflow, not a partially valid covariance. */
private fun sandwich(j: Array<DoubleArray>, c: DoubleArray): DoubleArray {
    val n = j.size
    val out = DoubleArray(n*n)
    for (a in 0 until n) for (b in a until n) {
        val v = (0..5).sumOf { k -> (0..5).sumOf { l -> j[a][k]*c[6*k+l]*j[b][l] } }
        check(v.isFinite()) { "Propagated covariance is not representable" }
        out[n*a+b] = v; out[n*b+a] = v
    }
    return out
}
private fun cartesian(c: DoubleArray): CartesianCovariance =
    CartesianCovariance(c[0],c[4],c[8],c[1],c[2],c[5])

private fun rotationGeometry(q: List<DoubleArray>,w: DoubleArray,total: Double): RigidRotationGeometry {
    val scale = q.maxOf { hypot(hypot(it[0],it[1]),it[2]) }
    require(scale.isFinite())
    requireGeometry(scale>0.0) { "Coincident controls" }
    val u = q.map { v -> DoubleArray(3) { v[it]/scale } }
    // Scatter eigenvectors are also inertia eigenvectors, in reversed eigenvalue order.
    // Calculate lever arms from cross products directly, avoiding trace-minus-eigenvalue
    // cancellation for a weakly observed rotation about a nearly collinear network.
    fun scatter(a:Int,b:Int) = u.indices.sumOf { i -> (w[i]/total)*u[i][a]*u[i][b] }
    val directions = CartesianCovariance(scatter(0,0),scatter(1,1),scatter(2,2),
        scatter(0,1),scatter(0,2),scatter(1,2)).confidenceEllipsoid(0.5).directions()
    val axes = (0..2).map { k ->
        val a = directions.copyOfRange(3*k,3*k+3)
        val lever = u.indices.fold(0.0) { h,i ->
            val v = u[i]
            val cross = hypot(hypot(a[1]*v[2]-a[2]*v[1],a[2]*v[0]-a[0]*v[2]),a[0]*v[1]-a[1]*v[0])
            hypot(h,sqrt(w[i]/total)*cross)
        }*scale
        check(lever.isFinite()) { "Rotation geometry overflow" }
        lever to a
    }.sortedBy { it.first }
    val arms = DoubleArray(3) { axes[it].first }
    val unique = arms[1]-arms[0] > 1e-12*arms[2]
    return RigidRotationGeometry(arms,if(unique) axes[0].second else null)
}
