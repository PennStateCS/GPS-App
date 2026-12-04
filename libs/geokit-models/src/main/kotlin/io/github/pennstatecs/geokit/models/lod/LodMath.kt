package io.github.pennstatecs.geokit.models.lod

import io.github.pennstatecs.geokit.models.analysis.HausdorffBoundsEstimator
import io.github.pennstatecs.geokit.models.mesh.MeshBox
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import kotlin.math.sqrt
import kotlin.math.tan

/** A perspective view: vertical field of view and viewport height in pixels. */
public class LodView(public val verticalFovDeg: Double, public val viewportHeightPx: Double) {
    init {
        require(verticalFovDeg > 0 && verticalFovDeg < 180) { "Field of view must be in (0, 180) degrees" }
        require(viewportHeightPx.isFinite() && viewportHeightPx > 0) { "Viewport height must be positive" }
    }
    /** Pixels per metre at unit distance: H / (2 tan(fov/2)). */
    public val pixelsPerRadian: Double get() = viewportHeightPx / (2 * tan(Math.toRadians(verticalFovDeg) / 2))
}

/**
 * Level-of-detail arithmetic in the screen-space-error form used by tiled 3D formats (3D Tiles' geometricError, for
 * example): a level whose geometric error is ε metres, seen from distance d, has screen-space error
 * ρ = ε · H / (2 d tan(fov/2)) pixels. These are perspective-projection small-angle formulas; d is distance from the eye
 * to the nearest point of the content's bounds (zero inside), which makes ρ conservative (never underestimated) for
 * content inside those bounds.
 */
public object LodMath {
    public fun screenSpaceErrorPx(geometricErrorM: Double, distanceM: Double, view: LodView): Double {
        require(geometricErrorM.isFinite() && geometricErrorM >= 0 && distanceM.isFinite() && distanceM >= 0) { "Error and distance must be finite and non-negative" }
        if (geometricErrorM == 0.0) return 0.0
        return if (distanceM == 0.0) Double.POSITIVE_INFINITY else geometricErrorM * view.pixelsPerRadian / distanceM
    }

    /** Distance beyond which a level with [geometricErrorM] shows at most [maxErrorPx] pixels. */
    public fun switchDistanceM(geometricErrorM: Double, maxErrorPx: Double, view: LodView): Double {
        require(geometricErrorM >= 0 && maxErrorPx > 0) { "Invalid error values" }
        return geometricErrorM * view.pixelsPerRadian / maxErrorPx
    }

    /** Euclidean distance from [eye] to the nearest point of [bounds]; 0 when the eye is inside. */
    public fun distanceToBounds(eye: MeshPoint, bounds: MeshBox): Double {
        val dx = maxOf(bounds.min.x - eye.x, 0.0, eye.x - bounds.max.x)
        val dy = maxOf(bounds.min.y - eye.y, 0.0, eye.y - bounds.max.y)
        val dz = maxOf(bounds.min.z - eye.z, 0.0, eye.z - bounds.max.z)
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    /**
     * Index of the coarsest level (levels ordered fine to coarse, geometric errors non-decreasing) whose screen-space
     * error is at most [maxErrorPx]; the finest (0) when none qualifies. With [previous] and [hysteresis] h ∈ [0, 1), a
     * switch to a coarser level needs ρ ≤ (1 − h)·max, so a viewer hovering at a switch distance does not flicker.
     */
    public fun select(geometricErrorsM: DoubleArray, distanceM: Double, view: LodView, maxErrorPx: Double, previous: Int? = null, hysteresis: Double = 0.0): Int {
        require(geometricErrorsM.isNotEmpty()) { "No levels" }
        for (i in 1 until geometricErrorsM.size) require(geometricErrorsM[i] >= geometricErrorsM[i - 1]) { "Levels must be ordered fine to coarse" }
        require(hysteresis in 0.0..0.999 && maxErrorPx > 0) { "Invalid selection parameters" }
        var best = 0
        for (i in geometricErrorsM.indices) {
            val limit = if (previous != null && i > previous) maxErrorPx * (1 - hysteresis) else maxErrorPx
            if (screenSpaceErrorPx(geometricErrorsM[i], distanceM, view) <= limit) best = i
        }
        return best
    }

    /**
     * A geometric error for a simplified mesh that is guaranteed (to rounding) not to be exceeded: the upper bound of
     * the symmetric Hausdorff distance between [full] and [simplified] ([HausdorffBoundsEstimator]). Null when the bound
     * cannot be established within [maxDistanceM] (the two surfaces are further apart somewhere).
     */
    public fun geometricErrorBoundM(full: TriangleMesh, simplified: TriangleMesh, spacingM: Double, maxDistanceM: Double): Double? =
        HausdorffBoundsEstimator.symmetric(full, simplified, spacingM, maxDistanceM).upperM
}
