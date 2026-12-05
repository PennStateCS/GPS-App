package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.Vec3

/**
 * The render path's resolution of a coordinate's model placement (Phase 2, Milestone B5).
 *
 * It pairs the authoritative [CanonicalPlacement] — the operator's physical adjustment as a
 * double-precision quaternion rotation, uniform scale and EUS translation — with the model-anchoring
 * metadata ([placementOrigin], [originOffset], [verticalOffsetM]) that the renderer needs to
 * reconstruct the derived base. The renderer builds its correction matrix from this through
 * [AuthoritativePlacement.fromCanonical]: the stored quaternion is used **directly**, never converted
 * to Euler angles and back (§6), and the chain stays in `Double` until the final `float[16]` renderer
 * boundary (§8).
 *
 * [canonical] is null for exactly the two unusable [CanonicalPlacement.ColumnState]s — a torn
 * ([CanonicalPlacement.ColumnState.Incomplete]) or corrupt ([CanonicalPlacement.ColumnState.Invalid])
 * record — with [statusReason] describing which. The renderer then skips the model and surfaces the
 * reason rather than inventing a placement (§9). A never-written placement is **not** null: it inherits
 * the model default, so an unassigned model-linked coordinate still renders.
 *
 * The scalar operator-input [io.github.pennstatecs.geokit.ar.model.ModelPlacement] the AR screen keeps
 * for gesture state and change detection is a derived, non-authoritative view of this; it never feeds
 * the render transform.
 */
data class ResolvedPlacement(
    val canonical: CanonicalPlacement?,
    val placementOrigin: ModelPlacementOrigin,
    val originOffset: Vec3,
    val verticalOffsetM: Float,
    /** Null when [canonical] is usable; otherwise why the stored record is unusable (torn/invalid). */
    val statusReason: String? = null,
) {
    /** True when the model can be drawn — i.e. a usable canonical placement is present. */
    val renderable: Boolean get() = canonical != null

    /**
     * This placement with an operator move (a saved-but-pending or session-only [ModelMove]) composed
     * onto the canonical adjustment. Yaw becomes the outermost rotation and the shift the outermost
     * EUS translation, reproducing the legacy `ModelPlacement + ModelMove` exactly while keeping the
     * quaternion authoritative. A non-renderable placement is returned unchanged.
     */
    fun withMove(move: ModelMove): ResolvedPlacement =
        if (canonical == null || move.isZero) this else copy(canonical = canonical.applyMove(move))

    /**
     * The renderer correction matrix (column-major `float[16]`) for a model of these [bounds] at the
     * given [globalScale], or null when this placement is not renderable. Built through
     * [AuthoritativePlacement.fromCanonical] — the single authoritative model→working transform.
     */
    fun correctionMatrix(
        bounds: ModelBounds,
        globalScale: Float,
        maxHalfExtent: Float = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f,
    ): FloatArray? = canonical?.let {
        AuthoritativePlacement.fromCanonical(
            it, bounds, globalScale, placementOrigin, originOffset, verticalOffsetM, maxHalfExtent,
        ).rendererColumnMajor()
    }

    companion object {
        /** No model / identity adjustment — renderable, changes nothing. */
        val IDENTITY: ResolvedPlacement =
            ResolvedPlacement(CanonicalPlacement.IDENTITY, ModelPlacementOrigin.CENTER, Vec3(0f, 0f, 0f), 0f)
    }
}
