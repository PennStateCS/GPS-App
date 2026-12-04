package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Eigen-decomposition of a real symmetric n×n matrix (row-major) by cyclic Jacobi rotations.
 *
 * The input is scaled by its largest absolute entry before iterating, so magnitudes from 10⁻³⁰⁰ to 10³⁰⁰ neither overflow
 * nor underflow, and the eigenvalues are scaled back afterwards. Iteration stops when the off-diagonal Frobenius norm is
 * below 10⁻¹⁷ of the diagonal norm (or exactly zero). Cyclic Jacobi converges quadratically; [converged] is still
 * reported so that callers can refuse a result instead of trusting it.
 *
 * Eigenvalues are ascending; [vectors] row i is the unit eigenvector for eigenvalue i.
 */
internal class SymmetricEigenResult(val values: DoubleArray, val vectors: Array<DoubleArray>, val converged: Boolean, val sweeps: Int)

internal fun symmetricEigen(m: DoubleArray, n: Int, maxSweeps: Int = 100): SymmetricEigenResult {
    require(n >= 1 && m.size == n * n) { "Expected an ${n}x$n matrix" }
    require(m.all(Double::isFinite)) { "Matrix entries must be finite" }
    val scale = m.maxOf { abs(it) }
    val v = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 1.0 else 0.0 } }
    if (scale == 0.0) return SymmetricEigenResult(DoubleArray(n), v, true, 0)
    val a = Array(n) { i -> DoubleArray(n) { j -> m[i * n + j] / scale } }
    var converged = false
    var sweeps = 0
    while (sweeps < maxSweeps) {
        var off = 0.0; var diag = 0.0
        for (i in 0 until n) { diag += a[i][i] * a[i][i]; for (j in i + 1 until n) off += a[i][j] * a[i][j] }
        if (off == 0.0 || off <= 1e-34 * diag) { converged = true; break }
        sweeps++
        for (p in 0 until n) for (q in p + 1 until n) {
            if (a[p][q] == 0.0) continue
            val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
            val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
            val c = 1 / sqrt(t * t + 1); val s = t * c
            for (k in 0 until n) { val x = a[k][p]; val y = a[k][q]; a[k][p] = c * x - s * y; a[k][q] = s * x + c * y }
            for (k in 0 until n) { val x = a[p][k]; val y = a[q][k]; a[p][k] = c * x - s * y; a[q][k] = s * x + c * y }
            for (k in 0 until n) { val x = v[k][p]; val y = v[k][q]; v[k][p] = c * x - s * y; v[k][q] = s * x + c * y }
        }
    }
    val order = (0 until n).sortedBy { a[it][it] }
    return SymmetricEigenResult(
        DoubleArray(n) { a[order[it]][order[it]] * scale },
        Array(n) { i -> DoubleArray(n) { k -> v[k][order[i]] } },
        converged, sweeps,
    )
}
