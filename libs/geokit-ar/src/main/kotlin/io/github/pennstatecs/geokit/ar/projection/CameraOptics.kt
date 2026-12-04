package io.github.pennstatecs.geokit.ar.projection

import kotlin.math.atan

/** Field-of-view relations for a pinhole camera. Angles in degrees. */
public object CameraOptics {
    /** Full field of view across [sizePx] pixels for a focal length of [focalPx] pixels: 2·atan(size / 2f). */
    public fun fieldOfViewDeg(sizePx: Double, focalPx: Double): Double {
        require(sizePx.isFinite() && sizePx > 0 && focalPx.isFinite() && focalPx > 0)
        return Math.toDegrees(2 * atan(sizePx / (2 * focalPx)))
    }

    /**
     * Horizontal and vertical full field of view of an OpenGL perspective projection matrix (column-major). The
     * frustum edges sit at x = (±1 + proj[8]) / proj[0] and y = (±1 + proj[9]) / proj[5] on the plane z = −1, so the
     * full angle is atan((1 + p8) / p0) + atan((1 − p8) / p0); for a centred principal point this is 2·atan(1 / p0).
     */
    public fun projectionFieldOfViewDeg(proj: FloatArray): Pair<Double, Double> {
        require(proj.size >= 16 && proj[0].isFinite() && proj[0] > 0f && proj[5].isFinite() && proj[5] > 0f &&
            proj[8].isFinite() && proj[9].isFinite())
        fun full(scale: Float, offset: Float) =
            Math.toDegrees(atan((1.0 + offset) / scale) + atan((1.0 - offset) / scale))
        return full(proj[0], proj[8]) to full(proj[5], proj[9])
    }
}
