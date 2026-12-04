package io.github.pennstatecs.geokit.geometry

import io.github.pennstatecs.geokit.stats.Ransac
import io.github.pennstatecs.geokit.stats.RansacOptions
import io.github.pennstatecs.geokit.stats.RansacResult
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Least-squares rigid transform between corresponding point sets (absolute orientation), by Horn's closed-form unit
 * quaternion method (Horn 1987): the rotation is the eigenvector of the largest eigenvalue of a 4×4 symmetric matrix
 * built from the centred cross-covariance, so a reflection is never returned. Centroids use two passes, so survey-scale
 * coordinates do not lose precision.
 *
 * Horn's eigenproblem squares the conditioning: when one rotation axis is weakly observed (nearly collinear points) its
 * eigenvector carries roundoff of order eps/gap (2.9·10⁻⁶ rad was measured for a 30 m line with one point 0.1 mm off it).
 * The rotation is therefore polished by up to three Gauss–Newton steps on the residuals (b − R a ≈ ω × R a, solved by QR),
 * each kept only if it does not increase the weighted objective — the same refinement as geokit-ar's RigidCalibration,
 * which `RigidSolverEquivalenceTest` checks this against.
 */
public object AbsoluteOrientation {
    /**
     * T minimising Σ wᵢ‖T(sourceᵢ) − targetᵢ‖². Null when the source points are collinear or coincident (the rotation
     * about their line is then undetermined) or all weights are zero.
     */
    public fun rigid(source: List<Vector3>, target: List<Vector3>, weights: DoubleArray? = null): RigidTransform3? {
        val n = source.size
        require(n == target.size) { "Point lists differ in length" }
        require(weights == null || (weights.size == n && weights.all { it.isFinite() && it >= 0.0 })) { "Weights must be finite, non-negative, one per point" }
        require(source.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() } && target.all { it.x.isFinite() && it.y.isFinite() && it.z.isFinite() }) { "Points must be finite" }
        if (n < 3) return null
        val w = weights ?: DoubleArray(n) { 1.0 }
        val sw = w.sum(); if (sw <= 0.0) return null
        val ca = centroid(source, w, sw); val cb = centroid(target, w, sw)
        val s = DoubleArray(9); val scatter = DoubleArray(9)
        for (i in 0 until n) {
            val a = source[i] - ca; val b = target[i] - cb
            val av = doubleArrayOf(a.x, a.y, a.z); val bv = doubleArrayOf(b.x, b.y, b.z)
            for (r in 0..2) for (c in 0..2) { s[r * 3 + c] += w[i] * av[r] * bv[c]; scatter[r * 3 + c] += w[i] * av[r] * av[c] }
        }
        val sv = symmetricEigen(scatter, 3)
        if (!sv.converged || sv.values[2] <= 0.0 || sv.values[1] <= 1e-20 * sv.values[2]) return null
        val (xx, xy, xz) = Triple(s[0], s[1], s[2]); val (yx, yy, yz) = Triple(s[3], s[4], s[5]); val (zx, zy, zz) = Triple(s[6], s[7], s[8])
        val nm = doubleArrayOf(
            xx + yy + zz, yz - zy, zx - xz, xy - yx,
            yz - zy, xx - yy - zz, xy + yx, zx + xz,
            zx - xz, xy + yx, -xx + yy - zz, yz + zy,
            xy - yx, zx + xz, yz + zy, -xx - yy + zz,
        )
        val e = symmetricEigen(nm, 4)
        if (!e.converged) return null
        // A tie between the two largest eigenvalues means two rotations fit equally well (a symmetric source mirrored).
        val spread = e.values.maxOf { abs(it) }
        if (!(e.values[3] - e.values[2] > 1e-12 * spread)) return null
        val q = e.vectors[3]   // eigenvector of the largest eigenvalue (rows are eigenvectors, ascending)
        val norm = sqrt(q.sumOf { it * it }); if (!(norm > 0.0)) return null
        val r0 = Rotation3.fromQuaternion(q[0] / norm, q[1] / norm, q[2] / norm, q[3] / norm)
        val r = refine(r0, source.map { it - ca }, target.map { it - cb }, w)
        return RigidTransform3(r, cb - r.apply(ca))
    }

    private fun refine(r0: Rotation3, a: List<Vector3>, b: List<Vector3>, w: DoubleArray): Rotation3 {
        fun objective(r: Rotation3) = a.indices.sumOf { i -> val d = b[i] - r.apply(a[i]); w[i] * (d dot d) }
        var r = r0; var best = objective(r)
        repeat(3) {
            if (best == 0.0) return r
            val rows = ArrayList<DoubleArray>(3 * a.size); val obs = ArrayList<Double>(3 * a.size); val wts = ArrayList<Double>(3 * a.size)
            for (i in a.indices) {
                val q = r.apply(a[i]); val d = b[i] - q
                rows += doubleArrayOf(0.0, q.z, -q.y); rows += doubleArrayOf(-q.z, 0.0, q.x); rows += doubleArrayOf(q.y, -q.x, 0.0)
                obs += d.x; obs += d.y; obs += d.z; repeat(3) { wts += w[i] }
            }
            val omega = try {
                io.github.pennstatecs.geokit.stats.WeightedLeastSquares.solve(rows.toTypedArray(), obs.toDoubleArray(), wts.toDoubleArray()).parameters()
            } catch (_: IllegalArgumentException) { return r }
            val next = Rotation3.fromRotationVector(Vector3(omega[0], omega[1], omega[2])) * r
            val value = objective(next)
            if (!(value <= best)) return r
            r = next; best = value
        }
        return r
    }

    private fun centroid(p: List<Vector3>, w: DoubleArray, sw: Double): Vector3 {
        var x = 0.0; var y = 0.0; var z = 0.0
        for (i in p.indices) { x += w[i] * p[i].x; y += w[i] * p[i].y; z += w[i] * p[i].z }
        val c0 = Vector3(x / sw, y / sw, z / sw)
        x = 0.0; y = 0.0; z = 0.0
        for (i in p.indices) { x += w[i] * (p[i].x - c0.x); y += w[i] * (p[i].y - c0.y); z += w[i] * (p[i].z - c0.z) }
        return c0 + Vector3(x / sw, y / sw, z / sw)
    }
}

/**
 * Outlier-resistant fits: deterministic [Ransac] (MSAC scoring by default) over minimal samples, then least-squares
 * re-fits on the inlier set. Residuals are perpendicular distances in metres (rigid: 3D distance between transformed
 * source and target). The threshold should be a few times the expected noise standard deviation (about 2–3σ); it
 * decides which points are inliers, and nothing here estimates it.
 */
public object RobustGeometricFit {
    /** Plane through the inliers by orthogonal regression ([GeometricFit.plane]). */
    public fun plane(points: List<Vector3>, options: RansacOptions): RansacResult<GeometricFit.PlaneFit> =
        Ransac.run(points.size, 3, options,
            fitMinimal = { idx -> minimalPlane(points[idx[0]], points[idx[1]], points[idx[2]]) },
            residual = { m, i -> abs(m.plane.normal dot (points[i] - m.centroid)) },
            refit = { idx -> runCatching { GeometricFit.plane(idx.map { points[it] }) }.getOrNull() })

    /** Line through the inliers by orthogonal regression ([GeometricFit.line]). */
    public fun line(points: List<Vector3>, options: RansacOptions): RansacResult<GeometricFit.LineFit> =
        Ransac.run(points.size, 2, options,
            fitMinimal = { idx -> runCatching { GeometricFit.line(listOf(points[idx[0]], points[idx[1]])) }.getOrNull() },
            residual = { m, i -> val q = points[i] - m.centroid; (q - m.direction * (q dot m.direction)).norm },
            refit = { idx -> runCatching { GeometricFit.line(idx.map { points[it] }) }.getOrNull() })

    /** Rigid transform taking [source] onto [target] ([AbsoluteOrientation.rigid] on the inliers). */
    public fun rigid(source: List<Vector3>, target: List<Vector3>, options: RansacOptions): RansacResult<RigidTransform3> {
        require(source.size == target.size) { "Point lists differ in length" }
        return Ransac.run(source.size, 3, options,
            fitMinimal = { idx -> AbsoluteOrientation.rigid(idx.map { source[it] }, idx.map { target[it] }) },
            residual = { m, i -> (m.applyPoint(source[i]) - target[i]).norm },
            refit = { idx -> AbsoluteOrientation.rigid(idx.map { source[it] }, idx.map { target[it] }) })
    }

    /** The plane through three points, or null when they are (numerically) collinear. */
    private fun minimalPlane(a: Vector3, b: Vector3, c: Vector3): GeometricFit.PlaneFit? {
        val u = b - a; val v = c - a; val n = u cross v
        if (!(n.norm > 1e-12 * u.norm * v.norm)) return null
        val centroid = a + (u + v) * (1.0 / 3.0)
        return GeometricFit.PlaneFit(Plane3.throughPoint(centroid, n), centroid, 0.0, 0.0, 0.0, 0.0)
    }
}
