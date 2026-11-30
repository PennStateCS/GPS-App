package app.surrealar.ui.openinar

/**
 * Main-thread submission state. Renderer ticks can change picking matrices even when GPU
 * submission fails; the last submitted camera is never exposed for picking after such a tick.
 * An identical already-projected overlay can remain visible briefly, but is never reprojected
 * using pending scene state.
 */
internal class RenderSubmissionState<T : Any> {
    enum class OverlayAction { PROJECT, HOLD, CLEAR }
    companion object {
        // At most one existing 30 Hz registration-overlay projection interval.
        const val MAX_OVERLAY_HOLD_NS = 33_000_000L
    }

    var pickFrame: T? = null
        private set
    private var submittedFrame: T? = null
    private var submittedAtNs = 0L
    private var width = 0
    private var height = 0

    fun beginTick() { pickFrame = null }

    fun clear() {
        pickFrame = null
        submittedFrame = null
        submittedAtNs = 0L
        width = 0
        height = 0
    }

    fun finish(frame: T, submitted: Boolean, valid: Boolean, nowNs: Long,
        viewportWidth: Int, viewportHeight: Int): OverlayAction {
        pickFrame = null
        if (!valid || viewportWidth <= 0 || viewportHeight <= 0) {
            clear()
            return OverlayAction.CLEAR
        }
        if (submitted) {
            pickFrame = frame
            submittedFrame = frame
            submittedAtNs = nowNs
            width = viewportWidth
            height = viewportHeight
            return OverlayAction.PROJECT
        }
        val elapsed = nowNs - submittedAtNs
        if (submittedFrame === frame && viewportWidth == width && viewportHeight == height &&
            elapsed in 0L..MAX_OVERLAY_HOLD_NS) return OverlayAction.HOLD
        clear()
        return OverlayAction.CLEAR
    }
}
