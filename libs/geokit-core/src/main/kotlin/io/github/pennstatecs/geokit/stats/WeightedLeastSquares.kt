package io.github.pennstatecs.geokit.stats

import kotlin.math.*

/** Full-rank weighted linear least squares with positive relative weights.
 * Uses column-scaled Householder QR, not normal equations. No automatic outlier removal.
 * Input rows are observations, columns are parameters. Residuals are observed minus fitted.
 * Rank deficiency and unrepresentable arithmetic are rejected, never silently regularized.
 */
public object WeightedLeastSquares {
    public fun solve(design: Array<DoubleArray>, observations: DoubleArray, weights: DoubleArray): LeastSquaresFit {
        val m = design.size
        require(m > 0 && observations.size == m && weights.size == m)
        val n = design[0].size
        require(n in 1..m && design.all { it.size == n && it.all(Double::isFinite) })
        require(observations.all(Double::isFinite) && weights.all { it.isFinite() && it > 0.0 })
        val maxWeight = weights.maxOrNull()!!
        val w = DoubleArray(m) { sqrt(weights[it])/sqrt(maxWeight) }
        require(w.all { it > 0.0 })
        val a = Array(m) { i -> DoubleArray(n) { j -> design[i][j]*w[i] } }
        val b = DoubleArray(m) { observations[it]*w[it] }
        val scales = DoubleArray(n) { j -> (0 until m).fold(0.0) { h,i -> hypot(h,a[i][j]) } }
        require(scales.all { it.isFinite() && it > 0.0 }) { "Zero or invalid design column" }
        for (i in 0 until m) for (j in 0 until n) a[i][j] /= scales[j]
        for (k in 0 until n) {
            val norm = (k until m).fold(0.0) { h,i -> hypot(h,a[i][k]) }
            require(norm > 1e-12) { "Rank deficient or nearly dependent design" }
            val alpha = if (a[k][k] >= 0) -norm else norm
            val v = DoubleArray(m-k) { a[k+it][k] }
            v[0] -= alpha
            val vn = v.fold(0.0) { h,x -> hypot(h,x) }
            for (i in v.indices) v[i] /= vn
            for (j in k until n) {
                val dot = v.indices.sumOf { v[it]*a[k+it][j] }
                for (i in v.indices) a[k+i][j] -= 2*v[i]*dot
            }
            val dot = v.indices.sumOf { v[it]*b[k+it] }
            for (i in v.indices) b[k+i] -= 2*v[i]*dot
            a[k][k] = alpha
        }
        val x = DoubleArray(n)
        for (i in n-1 downTo 0) x[i] = (b[i]-(i+1 until n).sumOf { a[i][it]*x[it] })/a[i][i]
        for (i in x.indices) x[i] /= scales[i]
        val residuals = DoubleArray(m) { i -> observations[i]-x.indices.sumOf { design[i][it]*x[it] } }
        require(x.all(Double::isFinite) && residuals.all(Double::isFinite)) { "Fit overflow" }
        val rms = residuals.indices.fold(0.0) { h,i -> hypot(h,residuals[i]*w[i]) } / sqrt(w.sumOf { it*it })
        require(rms.isFinite())
        // R from the scaled, normalized weighted design. Invert by triangular solves.
        val inv=Array(n){DoubleArray(n)}
        for(j in 0 until n) for(i in n-1 downTo 0)
            inv[i][j]=((if(i==j)1.0 else 0.0)-(i+1 until n).sumOf{a[i][it]*inv[it][j]})/a[i][i]
        val unit=DoubleArray(n*n){k ->
            val i=k/n; val j=k%n
            (0 until n).sumOf{(inv[i][it]/scales[i])*(inv[j][it]/scales[j])}
        }
        require(unit.all(Double::isFinite)) { "Parameter covariance overflow" }
        // For relative weights the estimated variance factor cancels maxWeight normalization.
        val dof=m-n
        val estimated=if(dof>0) {
            val factor=rms*rms*w.sumOf{it*it}/dof
            DoubleArray(unit.size){unit[it]*factor}.also{require(it.all(Double::isFinite))}
        } else null
        return LeastSquaresFit(x,residuals,rms,dof,unit,maxWeight,estimated)
    }
}

/** Fit snapshot. Arrays returned to consumers are defensive copies.
 * Weighted RMS is descriptive, not a parameter confidence interval.
 */
public class LeastSquaresFit internal constructor(
    parameters: DoubleArray, residuals: DoubleArray,
    public val weightedRms: Double, public val degreesOfFreedom: Int,
    private val normalizedUnitCovariance: DoubleArray,
    private val maxWeight: Double,
    private val estimatedCovariance: DoubleArray?,
) {
    private val p = parameters.copyOf()
    private val r = residuals.copyOf()
    public fun parameters(): DoubleArray = p.copyOf()
    public fun residuals(): DoubleArray = r.copyOf()
    /** Row-major covariance using supplied weights as absolute inverse variances. */
    public fun knownVarianceCovariance(): DoubleArray = DoubleArray(normalizedUnitCovariance.size) {
        (normalizedUnitCovariance[it]/maxWeight).also { v -> require(v.isFinite()) }
    }
    /** Row-major residual-scaled covariance for relative weights; null with zero redundancy. */
    public fun estimatedParameterCovariance(): DoubleArray? = estimatedCovariance?.copyOf()
}
