package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A plane n·p = d with unit normal [normal]. [offset] is d, the signed distance of the frame origin from the plane
 * along −normal. Signed distances are positive on the side the normal points to.
 */
public class Plane3(normal: Vector3, public val offset: Double) {
    public val normal: Vector3 = normal.unit()
    init { require(offset.isFinite()) { "Plane offset must be finite" } }

    public fun signedDistance(p: Vector3): Double = (normal dot p) - offset
    public fun project(p: Vector3): Vector3 = p - normal * signedDistance(p)
    override fun toString(): String = "Plane3(normal=$normal, offset=$offset)"

    public companion object {
        public fun throughPoint(point: Vector3, normal: Vector3): Plane3 { val n = normal.unit(); return Plane3(n, n dot point) }

        /** Plane through three points with normal (b − a) × (c − a); null when they are collinear relative to their spread. */
        public fun throughPoints(a: Vector3, b: Vector3, c: Vector3): Plane3? {
            val u = b - a; val v = c - a
            val n = u cross v
            if (n.norm <= 1e-12 * u.norm * v.norm || n.norm == 0.0) return null
            return throughPoint(a, n)
        }
    }
}

/** Closest point on a primitive and its Euclidean distance (metres when inputs are metres). */
public class ClosestPoint internal constructor(
    public val point: Vector3,
    public val distance: Double,
    /** Line or segment parameter t with point = start + t·(end − start); NaN for a triangle. */
    public val parameter: Double,
    /** Triangle barycentric weights (for a, b, c), or null for a line or segment. */
    public val barycentric: DoubleArray?,
)

/**
 * Exact closest-point and distance queries in a right-handed Cartesian frame. Units are the caller's; for large
 * projected coordinates (≥10⁵ m), subtract a nearby local origin first to keep millimetre precision.
 */
public object Geometry3 {
    /** Closest point on the infinite line through [a] and [b]; [a] ≠ [b]. */
    public fun closestOnLine(p: Vector3, a: Vector3, b: Vector3): ClosestPoint {
        val d = b - a
        val dd = d dot d
        require(dd > 0.0) { "Line points coincide" }
        val t = ((p - a) dot d) / dd
        val q = a + d * t
        return ClosestPoint(q, (p - q).norm, t, null)
    }

    /** Closest point on the segment [a, b]; a degenerate segment returns [a]. */
    public fun closestOnSegment(p: Vector3, a: Vector3, b: Vector3): ClosestPoint {
        val d = b - a
        val dd = d dot d
        val t = if (dd == 0.0) 0.0 else (((p - a) dot d) / dd).coerceIn(0.0, 1.0)
        val q = a + d * t
        return ClosestPoint(q, (p - q).norm, t, null)
    }

    /**
     * Closest point on triangle (a, b, c), including its edges and vertices (Voronoi-region method, Ericson,
     * Real-Time Collision Detection, §5.1.5). Degenerate triangles fall back to the closest of the three edges.
     */
    public fun closestOnTriangle(p: Vector3, a: Vector3, b: Vector3, c: Vector3): ClosestPoint {
        val ab = b - a; val ac = c - a
        val n = ab cross ac
        if (n.norm <= 1e-12 * ab.norm * ac.norm || n.norm == 0.0) {
            val e = listOf(closestOnSegment(p, a, b) to 0, closestOnSegment(p, b, c) to 1, closestOnSegment(p, c, a) to 2)
                .minByOrNull { it.first.distance }!!
            val t = e.first.parameter
            val bary = when (e.second) {
                0 -> doubleArrayOf(1 - t, t, 0.0); 1 -> doubleArrayOf(0.0, 1 - t, t); else -> doubleArrayOf(t, 0.0, 1 - t)
            }
            return ClosestPoint(e.first.point, e.first.distance, Double.NaN, bary)
        }
        fun result(u: Double, v: Double, w: Double): ClosestPoint {
            val q = a * u + b * v + c * w
            return ClosestPoint(q, (p - q).norm, Double.NaN, doubleArrayOf(u, v, w))
        }
        val ap = p - a
        val d1 = ab dot ap; val d2 = ac dot ap
        if (d1 <= 0 && d2 <= 0) return result(1.0, 0.0, 0.0)
        val bp = p - b
        val d3 = ab dot bp; val d4 = ac dot bp
        if (d3 >= 0 && d4 <= d3) return result(0.0, 1.0, 0.0)
        val vc = d1 * d4 - d3 * d2
        if (vc <= 0 && d1 >= 0 && d3 <= 0) { val v = d1 / (d1 - d3); return result(1 - v, v, 0.0) }
        val cp = p - c
        val d5 = ab dot cp; val d6 = ac dot cp
        if (d6 >= 0 && d5 <= d6) return result(0.0, 0.0, 1.0)
        val vb = d5 * d2 - d1 * d6
        if (vb <= 0 && d2 >= 0 && d6 <= 0) { val w = d2 / (d2 - d6); return result(1 - w, 0.0, w) }
        val va = d3 * d6 - d5 * d4
        if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
            val w = (d4 - d3) / ((d4 - d3) + (d5 - d6)); return result(0.0, 1 - w, w)
        }
        val denom = 1.0 / (va + vb + vc)
        val v = vb * denom; val w = vc * denom
        return result(1 - v - w, v, w)
    }

    /**
     * Shortest distance between two infinite lines, with the closest points on each. Null when the lines are
     * parallel relative to their direction lengths (every point pair along them is then equally close).
     */
    public fun lineToLine(a0: Vector3, a1: Vector3, b0: Vector3, b1: Vector3): Pair<Vector3, Vector3>? {
        val u = a1 - a0; val v = b1 - b0; val w = a0 - b0
        val a = u dot u; val b = u dot v; val c = v dot v; val d = u dot w; val e = v dot w
        val den = a * c - b * b
        if (den <= 1e-14 * a * c || den == 0.0) return null
        val s = (b * e - c * d) / den; val t = (a * e - b * d) / den
        return (a0 + u * s) to (b0 + v * t)
    }
}

/**
 * Least-squares line and plane fits by orthogonal regression (total least squares): they minimize perpendicular
 * distances, not vertical ones. Points are centred before the covariance is formed, so large coordinates are safe.
 */
public object GeometricFit {
    /** A fitted line: a point on it (the centroid), its unit direction, and perpendicular residual statistics. */
    public class LineFit internal constructor(
        public val centroid: Vector3, public val direction: Vector3,
        public val rmsDistance: Double, public val maxDistance: Double,
    )

    /**
     * A fitted plane and its flatness: RMS and maximum perpendicular distance, and the peak-to-valley range
     * (largest positive minus most negative signed distance, the usual "flatness" tolerance zone width).
     * [conditioning] is λ_min / λ_mid of the scatter matrix: near 1 means the points do not define a plane well
     * (for example, nearly collinear points have λ_mid ≈ λ_min ≈ 0, giving an unstable normal).
     */
    public class PlaneFit internal constructor(
        public val plane: Plane3, public val centroid: Vector3,
        public val rmsDistance: Double, public val maxDistance: Double, public val peakToValley: Double,
        public val conditioning: Double,
    )

    public fun line(points: List<Vector3>): LineFit {
        require(points.size >= 2) { "At least two points are required" }
        val (c, vals, vecs) = scatter(points)
        require(vals[2] > 0.0) { "Points coincide" }
        val dir = vecs[2]
        val d = points.map { val q = it - c; (q - dir * (q dot dir)).norm }
        return LineFit(c, dir, sqrt(d.sumOf { it * it } / d.size), d.maxOrNull()!!)
    }

    public fun plane(points: List<Vector3>): PlaneFit {
        require(points.size >= 3) { "At least three points are required" }
        val (c, vals, vecs) = scatter(points)
        require(vals[1] > 1e-24 * vals[2]) { "Points are collinear" }
        val plane = Plane3.throughPoint(c, vecs[0])
        val d = points.map { plane.normal dot (it - c) }  // centred: no large-coordinate cancellation
        return PlaneFit(plane, c, sqrt(d.sumOf { it * it } / d.size), d.maxOf { abs(it) },
            d.maxOrNull()!! - d.minOrNull()!!, vals[0] / vals[1])
    }

    /**
     * Inclination of a fitted line from the vertical axis [up] (default +Z), as (angle in radians, horizontal offset
     * per unit height). Used for plumbness of columns or poles; the sign of the fitted direction is ignored.
     */
    public fun inclinationFromVertical(fit: LineFit, up: Vector3 = Vector3.Z): Pair<Double, Double> {
        val u = up.unit()
        val along = abs(fit.direction dot u)
        val across = (fit.direction - u * (fit.direction dot u)).norm
        return atan2(across, along) to if (along == 0.0) Double.POSITIVE_INFINITY else across / along
    }

    /** Centroid, ascending eigenvalues and matching unit eigenvectors of the centred scatter matrix. */
    private fun scatter(points: List<Vector3>): Triple<Vector3, DoubleArray, Array<Vector3>> {
        val n = points.size
        val c = Vector3(points.sumOf { it.x } / n, points.sumOf { it.y } / n, points.sumOf { it.z } / n)
        val s = DoubleArray(9)
        for (p in points) {
            val q = doubleArrayOf(p.x - c.x, p.y - c.y, p.z - c.z)
            for (i in 0..2) for (j in 0..2) s[i * 3 + j] += q[i] * q[j]
        }
        val (vals, vecs) = SymmetricEigen3.decompose(s)
        return Triple(c, vals, vecs)
    }
}

/** Eigen-decomposition of a real symmetric 3×3 matrix (row-major) by cyclic Jacobi rotations. */
public object SymmetricEigen3 {
    /** Ascending eigenvalues and the matching orthonormal eigenvectors (right-handed set). */
    public fun decompose(m: DoubleArray): Pair<DoubleArray, Array<Vector3>> {
        require(m.size == 9 && m.all(Double::isFinite)) { "Expected 9 finite values" }
        for (i in 0..2) for (j in 0..2) {
            require(abs(m[i * 3 + j] - m[j * 3 + i]) <= 1e-12 * (abs(m[i * 3 + j]) + abs(m[j * 3 + i])) + 0.0) {
                "Matrix is not symmetric"
            }
        }
        val a = Array(3) { i -> DoubleArray(3) { j -> m[i * 3 + j] } }
        val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
        for (sweep in 0 until 64) {
            val off = hypot(hypot(a[0][1], a[0][2]), a[1][2])
            val diag = hypot(hypot(a[0][0], a[1][1]), a[2][2])
            if (off <= 1e-17 * diag || off == 0.0) break
            for ((p, q) in listOf(0 to 1, 0 to 2, 1 to 2)) {
                if (a[p][q] == 0.0) continue
                val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
                val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
                val c = 1 / sqrt(t * t + 1); val s = t * c
                for (k in 0..2) {
                    val akp = a[k][p]; val akq = a[k][q]
                    a[k][p] = c * akp - s * akq; a[k][q] = s * akp + c * akq
                }
                for (k in 0..2) {
                    val apk = a[p][k]; val aqk = a[q][k]
                    a[p][k] = c * apk - s * aqk; a[q][k] = s * apk + c * aqk
                }
                for (k in 0..2) {
                    val vkp = v[k][p]; val vkq = v[k][q]
                    v[k][p] = c * vkp - s * vkq; v[k][q] = s * vkp + c * vkq
                }
            }
        }
        val order = (0..2).sortedBy { a[it][it] }
        val vals = DoubleArray(3) { a[order[it]][order[it]] }
        val vecs = Array(3) { Vector3(v[0][order[it]], v[1][order[it]], v[2][order[it]]).unit() }
        if (((vecs[0] cross vecs[1]) dot vecs[2]) < 0) vecs[2] = -vecs[2]
        return vals to vecs
    }
}
