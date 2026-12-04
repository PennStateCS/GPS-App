package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.Candidate
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.Reason
import io.github.pennstatecs.geokit.ar.calibration.ControlCandidateAssistance.SuggestedRole
import io.github.pennstatecs.geokit.ar.calibration.ControlGeometryAssessment.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlCandidateAssistanceTest {
    private fun p(e: Double, n: Double, u: Double = 0.0) = CalibrationPoint(e, n, u)
    private fun controls(vararg points: CalibrationPoint, prefix: String = "f") =
        points.mapIndexed { i, q -> ControlPoint("$prefix$i", q, q) }
    private val check = controls(p(5.0, 1.0), prefix = "c")

    @Test fun `an off-line candidate makes a collinear rigid network solvable`() {
        val line = controls(p(0.0, 0.0), p(10.0, 0.0), p(20.0, 0.0))
        val ranked = ControlCandidateAssistance.rank(Model.RIGID, line, check,
            listOf(Candidate("onLine", p(30.0, 0.0)), Candidate("offLine", p(10.0, 8.0))))
        assertEquals("offLine", ranked.first().id)
        assertEquals(SuggestedRole.FIT, ranked.first().role)
        assertTrue(Reason.MAKES_SOLVABLE in ranked.first().reasons)
        val onLine = ranked.single { it.id == "onLine" }
        assertEquals(SuggestedRole.CHECK, onLine.role)
        assertEquals(listOf(Reason.INDEPENDENT_CHECK), onLine.reasons)
    }

    @Test fun `a second off-line control removes a critical control and outranks weaker candidates`() {
        val fit = controls(p(0.0, 0.0), p(10.0, 0.0), p(20.0, 0.0), p(10.0, 5.0))
        val ranked = ControlCandidateAssistance.rank(Model.RIGID, fit, check,
            listOf(Candidate("line", p(30.0, 0.0)), Candidate("opposite", p(10.0, -6.0))))
        val top = ranked.first()
        assertEquals("opposite", top.id)
        assertTrue(Reason.REMOVES_CRITICAL_CONTROL in top.reasons)
        assertEquals(1, top.criticalBefore)
        assertEquals(0, top.criticalAfter)
        assertTrue(top.conditioningAfter!! > top.conditioningBefore!!)
    }

    @Test fun `distant candidates reduce footprint extrapolation`() {
        val compact = controls(p(0.0, 0.0), p(1.0, 0.0), p(1.0, 1.0), p(0.0, 1.0))
        val footprint = listOf(p(0.0, 0.0), p(40.0, 0.0), p(40.0, 40.0), p(0.0, 40.0))
        val ranked = ControlCandidateAssistance.rank(Model.HEADING, compact, check,
            listOf(Candidate("near", p(2.0, 2.0)), Candidate("far", p(40.0, 40.0))), footprint)
        val far = ranked.first()
        assertEquals("far", far.id)
        assertTrue(Reason.REDUCES_FOOTPRINT_AMPLIFICATION in far.reasons)
        assertTrue(far.footprintAmplificationAfter!! < far.footprintAmplificationBefore!!)
    }

    @Test fun `candidates next to existing controls are redundant and ranked last`() {
        val fit = controls(p(0.0, 0.0), p(20.0, 0.0), p(0.0, 20.0), p(20.0, 20.0, 3.0), p(10.0, 10.0, -2.0))
        val ranked = ControlCandidateAssistance.rank(Model.TRANSLATION, fit, check,
            listOf(Candidate("dup", p(0.001, 0.0)), Candidate("away", p(-15.0, 10.0)), Candidate("same", p(20.0, 0.0))))
        assertEquals(listOf("away", "dup", "same"), ranked.map { it.id })
        assertEquals(SuggestedRole.CHECK, ranked[0].role)
        for (s in ranked.drop(1)) {
            assertEquals(SuggestedRole.NONE, s.role)
            assertEquals(listOf(Reason.REDUNDANT_NEAR_EXISTING), s.reasons)
        }
        assertEquals(0.0, ranked.single { it.id == "same" }.nearestExistingM, 0.0)
    }

    @Test fun `checks farther from existing controls rank first`() {
        val fit = controls(p(0.0, 0.0), p(10.0, 0.0), p(0.0, 10.0), p(10.0, 10.0))
        val ranked = ControlCandidateAssistance.rank(Model.TRANSLATION, fit, check,
            listOf(Candidate("a", p(5.0, 4.0)), Candidate("b", p(30.0, 30.0))))
        assertEquals(listOf("b", "a"), ranked.map { it.id })
        assertTrue(ranked.all { it.role == SuggestedRole.CHECK })
    }

    @Test fun `with no fit controls any candidate makes translation solvable`() {
        val ranked = ControlCandidateAssistance.rank(Model.TRANSLATION, emptyList(), emptyList(),
            listOf(Candidate("x", p(1.0, 2.0))))
        assertEquals(SuggestedRole.FIT, ranked.single().role)
        assertTrue(Reason.MAKES_SOLVABLE in ranked.single().reasons)
    }

    @Test fun `input validation and determinism`() {
        val fit = controls(p(0.0, 0.0), p(10.0, 0.0), p(0.0, 10.0))
        assertTrue(ControlCandidateAssistance.rank(Model.RIGID, fit, check, emptyList()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            ControlCandidateAssistance.rank(Model.RIGID, fit, check, listOf(Candidate("f0", p(1.0, 1.0))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ControlCandidateAssistance.rank(Model.RIGID, fit, check, listOf(Candidate("x", p(1.0, 1.0)), Candidate("x", p(2.0, 2.0))))
        }
        assertThrows(IllegalArgumentException::class.java) { Candidate(" ", p(0.0, 0.0)) }
        val candidates = (0 until 12).map { Candidate("k$it", p(it * 3.0 - 15, (it % 4) * 7.0 - 9, (it % 3).toDouble())) }
        val a = ControlCandidateAssistance.rank(Model.RIGID, fit, check, candidates).map { it.id }
        val b = ControlCandidateAssistance.rank(Model.RIGID, fit, check, candidates.reversed()).map { it.id }
        assertEquals(a, b)
    }

    @Test fun `a neighbour of a critical control is still worth fitting`() {
        val fit = controls(p(0.0, 0.0), p(10.0, 0.0), p(20.0, 0.0), p(10.0, 5.0))
        val s = ControlCandidateAssistance.rank(Model.RIGID, fit, check, listOf(Candidate("beside", p(10.3, 5.0)))).single()
        assertTrue(s.nearestExistingM < 0.05 * 20.0)
        assertEquals(SuggestedRole.FIT, s.role)
        assertTrue(Reason.REMOVES_CRITICAL_CONTROL in s.reasons)
    }

    @Test fun `a millimetre neighbour does not count as fixing critical controls`() {
        // Two heading controls are both critical. A third 1 mm from one of them makes their redundancy nonzero but
        // negligible, so it is reported as redundant; a well-separated third control is worth fitting.
        val fit = controls(p(0.0, 0.0), p(10.0, 0.0))
        val ranked = ControlCandidateAssistance.rank(Model.HEADING, fit, check,
            listOf(Candidate("mm", p(10.0, 0.001)), Candidate("wide", p(30.0, 25.0))))
        assertEquals(SuggestedRole.FIT, ranked.single { it.id == "wide" }.role)
        val mm = ranked.single { it.id == "mm" }
        assertEquals(SuggestedRole.NONE, mm.role)
        assertEquals(listOf(Reason.REDUNDANT_NEAR_EXISTING), mm.reasons)
    }
}
