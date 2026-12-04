package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*
import org.junit.Assert.*
import org.junit.Test

class RegistrationDiagnosticReportTest {
    @Test fun allAdvisoriesAndAcceptanceFailuresRemainVisible() {
        val p=CalibrationPoint(0.0,0.0,0.0)
        val result=RegistrationAssessment.calculate(listOf(ControlPoint("a",p,p)),
            emptyList(),.1,RegistrationQuality.Criteria(enforce=true))
        val extra=listOf("Model reference provenance not established",
            "Heading-only conditional uncertainty example","Future diagnostic with unknown category")
        val updated=result.copy(assessment=result.assessment.copy(warnings=result.assessment.warnings+extra))
        val report=RegistrationDiagnosticReport.format(updated)
        for(warning in updated.assessment.warnings) assertTrue(warning,report.contains(warning))
        for(failure in updated.quality.translation!!.failures) assertTrue(failure,report.contains(failure))
        assertTrue(report.contains("Configured acceptance criteria — enforced"))
        assertTrue(report.contains("Other diagnostics"))
    }

    @Test fun geometryGuidanceIsReportedPerSolvedModel() {
        val p=CalibrationPoint(0.0,0.0,0.0)
        val report=RegistrationDiagnosticReport.format(RegistrationAssessment.calculate(listOf(ControlPoint("a",p,p)),
            emptyList(),.1,RegistrationQuality.Criteria()))
        assertTrue(report,report.contains("Control geometry by registration model"))
        assertTrue(report,report.contains("Translation only: solvable, geometrically weak"))
        assertTrue(report,report.contains("Translation + heading: cannot be determined from these controls"))
        assertTrue(report,report.contains("Add an independent check control"))
    }
}
