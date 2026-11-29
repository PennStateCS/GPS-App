package io.github.pennstatecs.geokit.ar.projection

/**
 * Where an off-screen indicator sits on the screen edge, and which way it points.
 *
 * [edgeX]/[edgeY] are screen pixels (origin top-left, y down), always inside the margin-inset
 * viewport. [angleDeg] is the direction from the viewport centre toward the projected point, in
 * screen axes: 0 = right, 90 = down, -90 = up, ±180 = left (`atan2(dy, dx)` in degrees, range
 * -180..180). All three values are finite.
 */
public data class ScreenEdgePoint(val edgeX: Float, val edgeY: Float, val angleDeg: Float)

/**
 * Intersects the ray from the viewport centre toward the unclamped projected point ([sx], [sy])
 * (pixels, y down, e.g. [ScreenProjection.sx]/[ScreenProjection.sy]) with the viewport inset by
 * [margin] pixels on every side, and returns that edge point plus the direction angle.
 *
 * Returns null, never NaN or an out-of-viewport point, when:
 * - [w] or [h] is not positive;
 * - [sx] or [sy] is not finite;
 * - [margin] is not finite, is negative, or is not smaller than half of the smaller viewport side
 *   (no usable inset area is left);
 * - the point is exactly at the viewport centre (no direction).
 */
public fun screenEdgePoint(
    sx: Float,
    sy: Float,
    w: Int,
    h: Int,
    margin: Float,
): ScreenEdgePoint? {
    if (w <= 0 || h <= 0) return null
    if (!sx.isFinite() || !sy.isFinite()) return null
    if (!margin.isFinite() || margin < 0f || margin >= minOf(w, h) / 2f) return null
    val cx = w / 2f
    val cy = h / 2f
    val dx = sx - cx
    val dy = sy - cy
    if (dx == 0f && dy == 0f) return null

    val tRight = if (dx > 0f) (w - margin - cx) / dx else Float.MAX_VALUE
    val tLeft = if (dx < 0f) (margin - cx) / dx else Float.MAX_VALUE
    val tBottom = if (dy > 0f) (h - margin - cy) / dy else Float.MAX_VALUE
    val tTop = if (dy < 0f) (margin - cy) / dy else Float.MAX_VALUE

    val t = minOf(tRight, tLeft, tBottom, tTop)
    if (t <= 0f || t == Float.MAX_VALUE) return null

    val ex = (cx + t * dx).coerceIn(margin, w - margin)
    val ey = (cy + t * dy).coerceIn(margin, h - margin)
    val angleDeg = Math.toDegrees(Math.atan2(dy.toDouble(), dx.toDouble())).toFloat()
    return ScreenEdgePoint(ex, ey, angleDeg)
}
