package app.surrealar.ui.viewpoints

import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** A running capture survives activity recreation (dark mode, font size, locale); a real close cancels it. */
class CaptureRecreationRuleTest {
    private val capturing = ObservationSession.State.Capturing(Instant.EPOCH, 5, 3, "FIX", 0.02, 0.03, null)
    private val rule = AddCoordinateDialogFragment.Companion::cancelsCaptureOnDestroyView

    @Test fun `recreation never cancels`() {
        for (state in listOf(capturing, ObservationSession.State.Idle, ObservationSession.State.Paused("x"))) {
            assertFalse("$state", rule(true, state))
        }
    }

    @Test fun `closing cancels an unfinished capture but keeps a completed one`() {
        assertTrue(rule(false, capturing))
        assertTrue(rule(false, ObservationSession.State.Idle))
    }
}
