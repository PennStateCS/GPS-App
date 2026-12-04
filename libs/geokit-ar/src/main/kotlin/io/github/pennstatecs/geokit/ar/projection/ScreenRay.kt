package io.github.pennstatecs.geokit.ar.projection

import io.github.pennstatecs.geokit.ar.frame.ArFrames
import kotlin.math.sqrt

/** A world-space ray: [origin] (x, y, z) and unit [direction] (x, y, z), metres. */
public class ScreenRay internal constructor(origin: DoubleArray, direction: DoubleArray) {
    private val o = origin.copyOf()
    private val d = direction.copyOf()
    public fun origin(): DoubleArray = o.copyOf()
    public fun direction(): DoubleArray = d.copyOf()
}

/**
 * The world ray through screen pixel ([xPx], [yPx], y down) for a camera with world→camera [view] and [proj] matrices
 * (column-major). The ray starts at the camera position and passes through the point on the far plane under the pixel.
 * Null when the view has no size, the view-projection matrix is singular, or the pixel does not map to a finite
 * direction.
 */
public fun screenRay(view: FloatArray, proj: FloatArray, xPx: Float, yPx: Float, widthPx: Int, heightPx: Int): ScreenRay? {
    if (widthPx <= 0 || heightPx <= 0 || !xPx.isFinite() || !yPx.isFinite()) return null
    val inverse = ArFrames.invert(ArFrames.multiplyMM(proj, view)) ?: return null
    val far = ArFrames.multiplyMV(inverse, floatArrayOf(ArFrames.screenToNdcX(xPx, widthPx), ArFrames.screenToNdcY(yPx, heightPx), 1f, 1f))
    if (far[3] == 0f) return null
    val camera = ArFrames.cameraPosition(view)
    val origin = DoubleArray(3) { camera[it].toDouble() }
    val delta = DoubleArray(3) { (far[it] / far[3]).toDouble() - origin[it] }
    val length = sqrt(delta[0] * delta[0] + delta[1] * delta[1] + delta[2] * delta[2])
    if (!(length > 0.0 && length.isFinite()) || origin.any { !it.isFinite() }) return null
    return ScreenRay(origin, DoubleArray(3) { delta[it] / length })
}

/**
 * Screen-space rectangle covering the projected corners of a world axis-aligned box.
 * [behindCamera] is true when at least one corner is behind the camera; the rectangle then covers only the visible
 * corners (and is empty when none are), and callers usually treat the box as surrounding the viewer.
 */
public class ScreenBox internal constructor(
    public val minX: Float, public val minY: Float, public val maxX: Float, public val maxY: Float,
    public val behindCamera: Boolean,
) {
    /** True when at least one corner projected in front of the camera. */
    public val hasArea: Boolean get() = minX <= maxX && minY <= maxY

    /** Whether ([x], [y]) lies inside the rectangle grown by [slackPx] on every side. */
    public fun contains(x: Float, y: Float, slackPx: Float = 0f): Boolean =
        hasArea && x in (minX - slackPx)..(maxX + slackPx) && y in (minY - slackPx)..(maxY + slackPx)
}

/**
 * Projects the 8 corners of the world box [box] = (minX, minY, minZ, maxX, maxY, maxZ) through the view-projection
 * matrix [vp] with [projectToScreen]. Null when the view has no size.
 */
public fun projectBoxToScreen(box: FloatArray, vp: FloatArray, widthPx: Int, heightPx: Int): ScreenBox? {
    require(box.size == 6)
    if (widthPx <= 0 || heightPx <= 0) return null
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    var behind = false
    for (i in 0 until 8) {
        val corner = floatArrayOf(if (i and 1 == 0) box[0] else box[3], if (i and 2 == 0) box[1] else box[4],
            if (i and 4 == 0) box[2] else box[5], 1f)
        val sp = projectToScreen(corner, vp, widthPx, heightPx)
        if (sp == null) { behind = true; continue }
        minX = minOf(minX, sp.sx); maxX = maxOf(maxX, sp.sx); minY = minOf(minY, sp.sy); maxY = maxOf(maxY, sp.sy)
    }
    return ScreenBox(minX, minY, maxX, maxY, behind)
}
