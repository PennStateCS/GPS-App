package app.surrealar.ui.openinar

import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.SuggestedRole
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import io.github.pennstatecs.geokit.gnss.model.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RegistrationCandidateSuggestionsTest {
    private fun point(id: String) = CoordinateEntity(id = id, name = "Name $id", latitude = 40.0, longitude = -76.0,
        altitude = 300.0, timestamp = 1L, icon = "pin", color = 0, provider = Provider.EXTERNAL_TCP)
    private fun c(id: String, e: Double, n: Double) = CalibrationPoint(e, n, 0.0).let { ControlPoint(id, it, it) }

    private val enu = mapOf(
        "fit1" to CalibrationPoint(0.0, 0.0, 0.0), "fit2" to CalibrationPoint(10.0, 0.0, 0.0),
        "off" to CalibrationPoint(30.0, 25.0, 0.0), "far" to CalibrationPoint(2000.0, 0.0, 0.0),
        "bad" to CalibrationPoint(5.0, 5.0, 0.0), "dup" to CalibrationPoint(10.0, 0.001, 0.0))

    private fun rank(correction: HeadingTransform? = null) = RegistrationCandidateSuggestions.rank(
        listOf(c("fit1", 0.0, 0.0), c("fit2", 10.0, 0.0)), emptyList(), enu.keys.map(::point),
        { if (it.id == "bad") "Survey capture provenance unavailable" else null }, { enu.getValue(it.id) }, correction)

    @Test fun `only eligible, unpaired, nearby points are ranked`() {
        val ids = rank().map { it.id }.toSet()
        assertEquals(setOf("off", "dup"), ids)
        assertFalse("paired", "fit1" in ids)
        assertFalse("ineligible provenance", "bad" in ids)
        assertFalse("beyond ${RegistrationCandidateSuggestions.MAX_DISTANCE_M} m", "far" in ids)
    }

    @Test fun `redundant neighbours are omitted and suggestions are worded as advisory`() {
        val ranked = rank()
        assertEquals(SuggestedRole.NONE, ranked.single { it.id == "dup" }.role)
        val text = RegistrationCandidateSuggestions.format(ranked, enu.keys.associateWith { "Name $it" })
        assertTrue(text, text.contains("Advisory only"))
        assertTrue(text, text.contains("Name off"))
        assertFalse(text, text.contains("Name dup"))
        assertTrue(text, text.contains("1 nearby point(s) omitted"))
    }

    @Test fun `approximate sources undo the calculated correction`() {
        // A pure translation correction moves the candidate's approximate model position by the inverse offset:
        // "dup" is then 90 m from the controls instead of 1 mm, and a well-separated third control is worth fitting.
        val shifted = rank(HeadingTransform(0.0, CalibrationPoint(100.0, 0.0, 0.0))).single { it.id == "dup" }
        assertTrue(shifted.nearestExistingM > 89.0)
        assertEquals(SuggestedRole.FIT, shifted.role)
    }

    @Test fun `no candidates gives explicit guidance`() {
        val text = RegistrationCandidateSuggestions.format(emptyList(), emptyMap())
        assertTrue(text.contains("No eligible survey point"))
    }

    @Test fun `footprint extrapolation reaches the ranking`() {
        // Three compact controls under a 400 m model: a distant point is suggested to reduce extrapolation.
        val fit = listOf(c("fit1", 0.0, 0.0), c("fit2", 10.0, 0.0), c("fit3", 0.0, 10.0))
        val footprint = listOf(CalibrationPoint(0.0, 0.0, 0.0), CalibrationPoint(400.0, 0.0, 0.0),
            CalibrationPoint(400.0, 400.0, 0.0), CalibrationPoint(0.0, 400.0, 0.0))
        val far = CalibrationPoint(400.0, 400.0, 0.0)
        val s = RegistrationCandidateSuggestions.rank(fit, emptyList(), listOf(point("corner")), { null }, { far },
            null, footprint).single()
        assertEquals(SuggestedRole.FIT, s.role)
        assertTrue(s.reasons.toString(), io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.Reason
            .REDUCES_FOOTPRINT_AMPLIFICATION in s.reasons)
    }
}
