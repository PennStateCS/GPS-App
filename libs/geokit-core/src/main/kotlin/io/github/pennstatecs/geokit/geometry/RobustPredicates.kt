package io.github.pennstatecs.geokit.geometry

import java.math.BigDecimal
import kotlin.math.abs

/**
 * Exact-sign geometric predicates on double coordinates: the sign returned is the sign of the exact real determinant of
 * the given doubles, never a rounding artefact. Each first evaluates in floating point and accepts the sign when the
 * magnitude exceeds a forward error bound (Shewchuk 1997, "stage A" bounds); otherwise it recomputes the determinant
 * exactly with BigDecimal, which represents every finite double exactly. Typical inputs take the fast path; nearly
 * degenerate ones (collinear survey points, coplanar faces) take the exact path, which is slower but bounded.
 *
 * Inputs must be finite. Signs: +1, 0, −1.
 *
 * The stage-A bounds assume no underflow. Overflow is safe (an infinite or NaN determinant or bound fails the test and
 * falls through to the exact path), and orient2d is safe under underflow (its determinant is one exact subtraction of two
 * monotonically rounded products). orient3d and incircle are not: with coordinate differences near 10⁻¹⁰⁸ their
 * products underflow and the fast path returned wrong signs (207 of 114 230 random cases for orient3d). They therefore
 * take the exact path whenever a nonzero coordinate difference is smaller than 2⁻³⁰⁰ (orient3d) or 2⁻²²⁵ (incircle),
 * which keeps every nonzero intermediate product a normal double.
 */
public object RobustPredicates {
    private const val EPS = 1.1102230246251565e-16                 // 2⁻⁵³, unit roundoff
    private const val CCW_BOUND = (3.0 + 16.0 * EPS) * EPS
    private const val O3D_BOUND = (7.0 + 56.0 * EPS) * EPS
    private const val ICC_BOUND = (10.0 + 96.0 * EPS) * EPS
    /** 2⁻³⁰⁰: nonzero differences ≥ this keep orient3d's 3-products ≥ 2⁻⁹⁵² (normal). */
    private val O3D_TINY = Math.scalb(1.0, -300)
    /** 2⁻²²⁵: nonzero differences ≥ this keep incircle's 4-products ≥ 2⁻⁹⁵² (normal). */
    private val ICC_TINY = Math.scalb(1.0, -225)

    private fun tiny(t: Double, vararg d: Double): Boolean { for (x in d) if (x != 0.0 && abs(x) < t) return true; return false }

    /** +1 when a, b, c turn counter-clockwise (c left of a→b), −1 clockwise, 0 collinear. */
    public fun orient2d(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Int {
        val l = (ax - cx) * (by - cy); val r = (ay - cy) * (bx - cx)
        val det = l - r
        val bound = CCW_BOUND * (abs(l) + abs(r))
        if (det > bound || -det > bound) return if (det > 0) 1 else -1
        return exactOrient2d(ax, ay, bx, by, cx, cy)
    }

    /**
     * +1 when d lies below the plane through a, b, c (a, b, c counter-clockwise seen from above), −1 above, 0 coplanar:
     * the sign of det[a − d; b − d; c − d] (Shewchuk's convention).
     */
    public fun orient3d(a: Vector3, b: Vector3, c: Vector3, d: Vector3): Int {
        val adx = a.x - d.x; val ady = a.y - d.y; val adz = a.z - d.z
        val bdx = b.x - d.x; val bdy = b.y - d.y; val bdz = b.z - d.z
        val cdx = c.x - d.x; val cdy = c.y - d.y; val cdz = c.z - d.z
        if (tiny(O3D_TINY, adx, ady, adz, bdx, bdy, bdz, cdx, cdy, cdz)) return exactOrient3d(a, b, c, d)
        val bdxcdy = bdx * cdy; val cdxbdy = cdx * bdy
        val cdxady = cdx * ady; val adxcdy = adx * cdy
        val adxbdy = adx * bdy; val bdxady = bdx * ady
        val det = adz * (bdxcdy - cdxbdy) + bdz * (cdxady - adxcdy) + cdz * (adxbdy - bdxady)
        val permanent = (abs(bdxcdy) + abs(cdxbdy)) * abs(adz) + (abs(cdxady) + abs(adxcdy)) * abs(bdz) + (abs(adxbdy) + abs(bdxady)) * abs(cdz)
        val bound = O3D_BOUND * permanent
        if (det > bound || -det > bound) return if (det > 0) 1 else -1
        return exactOrient3d(a, b, c, d)
    }

    /** For counter-clockwise a, b, c: +1 when d is strictly inside their circumcircle, −1 outside, 0 on it (sign flips for clockwise). */
    public fun incircle(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Int {
        val adx = ax - dx; val ady = ay - dy; val bdx = bx - dx; val bdy = by - dy; val cdx = cx - dx; val cdy = cy - dy
        if (tiny(ICC_TINY, adx, ady, bdx, bdy, cdx, cdy)) return exactIncircle(ax, ay, bx, by, cx, cy, dx, dy)
        val bdxcdy = bdx * cdy; val cdxbdy = cdx * bdy; val alift = adx * adx + ady * ady
        val cdxady = cdx * ady; val adxcdy = adx * cdy; val blift = bdx * bdx + bdy * bdy
        val adxbdy = adx * bdy; val bdxady = bdx * ady; val clift = cdx * cdx + cdy * cdy
        val det = alift * (bdxcdy - cdxbdy) + blift * (cdxady - adxcdy) + clift * (adxbdy - bdxady)
        val permanent = (abs(bdxcdy) + abs(cdxbdy)) * alift + (abs(cdxady) + abs(adxcdy)) * blift + (abs(adxbdy) + abs(bdxady)) * clift
        val bound = ICC_BOUND * permanent
        if (det > bound || -det > bound) return if (det > 0) 1 else -1
        return exactIncircle(ax, ay, bx, by, cx, cy, dx, dy)
    }

    /** Whether closed segments p1p2 and q1q2 share a point (touching and collinear overlap included), decided exactly. */
    public fun segmentsIntersect(p1x: Double, p1y: Double, p2x: Double, p2y: Double, q1x: Double, q1y: Double, q2x: Double, q2y: Double): Boolean {
        val d1 = orient2d(q1x, q1y, q2x, q2y, p1x, p1y); val d2 = orient2d(q1x, q1y, q2x, q2y, p2x, p2y)
        val d3 = orient2d(p1x, p1y, p2x, p2y, q1x, q1y); val d4 = orient2d(p1x, p1y, p2x, p2y, q2x, q2y)
        if (d1 * d2 < 0 && d3 * d4 < 0) return true
        fun on(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) =
            minOf(ax, bx) <= cx && cx <= maxOf(ax, bx) && minOf(ay, by) <= cy && cy <= maxOf(ay, by)
        return (d1 == 0 && on(q1x, q1y, q2x, q2y, p1x, p1y)) || (d2 == 0 && on(q1x, q1y, q2x, q2y, p2x, p2y)) ||
            (d3 == 0 && on(p1x, p1y, p2x, p2y, q1x, q1y)) || (d4 == 0 && on(p1x, p1y, p2x, p2y, q2x, q2y))
    }

    private fun b(v: Double): BigDecimal { require(v.isFinite()) { "Coordinates must be finite" }; return BigDecimal(v) }

    internal fun exactOrient2d(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Int {
        val acx = b(ax).subtract(b(cx)); val bcx = b(bx).subtract(b(cx)); val acy = b(ay).subtract(b(cy)); val bcy = b(by).subtract(b(cy))
        return acx.multiply(bcy).subtract(acy.multiply(bcx)).signum()
    }

    internal fun exactOrient3d(a: Vector3, b: Vector3, c: Vector3, d: Vector3): Int {
        val dx = b(d.x); val dy = b(d.y); val dz = b(d.z)
        val adx = b(a.x) - dx; val ady = b(a.y) - dy; val adz = b(a.z) - dz
        val bdx = b(b.x) - dx; val bdy = b(b.y) - dy; val bdz = b(b.z) - dz
        val cdx = b(c.x) - dx; val cdy = b(c.y) - dy; val cdz = b(c.z) - dz
        val det = adz * (bdx * cdy - cdx * bdy) + bdz * (cdx * ady - adx * cdy) + cdz * (adx * bdy - bdx * ady)
        return det.signum()
    }

    internal fun exactIncircle(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, dx: Double, dy: Double): Int {
        val ddx = b(dx); val ddy = b(dy)
        val adx = b(ax) - ddx; val ady = b(ay) - ddy; val bdx = b(bx) - ddx; val bdy = b(by) - ddy; val cdx = b(cx) - ddx; val cdy = b(cy) - ddy
        val al = adx * adx + ady * ady; val bl = bdx * bdx + bdy * bdy; val cl = cdx * cdx + cdy * cdy
        return (al * (bdx * cdy - cdx * bdy) + bl * (cdx * ady - adx * cdy) + cl * (adx * bdy - bdx * ady)).signum()
    }
}
