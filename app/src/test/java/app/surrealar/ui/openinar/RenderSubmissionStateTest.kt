package app.surrealar.ui.openinar

import org.junit.Assert.*
import org.junit.Test

class RenderSubmissionStateTest {
    private val state = RenderSubmissionState<Any>()
    private val a = Any()
    private val b = Any()
    private fun finish(frame: Any = a, submitted: Boolean = false, valid: Boolean = true,
        time: Long = 10L, width: Int = 100) =
        state.finish(frame,submitted,valid,time,width,100)

    @Test fun identicalSkippedFrameHoldsOverlayButNeverPicking() {
        assertEquals(RenderSubmissionState.OverlayAction.PROJECT,finish(submitted=true))
        assertSame(a,state.pickFrame)
        state.beginTick()
        assertNull(state.pickFrame)
        assertEquals(RenderSubmissionState.OverlayAction.HOLD,finish(time=10L+16_000_000L))
        assertNull(state.pickFrame)
        assertEquals(RenderSubmissionState.OverlayAction.PROJECT,finish(b,true,time=20_000_000L))
        assertSame(b,state.pickFrame)
    }

    @Test fun newFrameTrackingLossResizeOrTimeoutClearsOverlay() {
        finish(submitted=true)
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish(b))
        finish(submitted=true)
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish(valid=false))
        assertNull(state.pickFrame)
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish())
        finish(submitted=true)
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish(width=101))
        finish(submitted=true)
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish(time=11L+RenderSubmissionState.MAX_OVERLAY_HOLD_NS))
    }

    @Test fun lifecycleClearAndInvalidSubmissionCannotResurrectState() {
        finish(submitted=true)
        state.clear()
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish())
        assertEquals(RenderSubmissionState.OverlayAction.CLEAR,finish(submitted=true,valid=false))
        assertNull(state.pickFrame)
    }
}
