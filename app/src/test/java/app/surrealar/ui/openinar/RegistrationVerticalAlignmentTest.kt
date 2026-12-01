package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*
import io.github.pennstatecs.geokit.ar.model.ModelMove
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.junit.Assert.*
import org.junit.Test

class RegistrationVerticalAlignmentTest {
    private fun p(e:Double,n:Double,u:Double)=CalibrationPoint(e,n,u)
    private val criteria=RegistrationQuality.Criteria()
    @Test fun weightedVerticalFitPreservesHorizontalAndUsesOneParameterVariance() {
        val fit=listOf(ControlPoint("a",p(0.0,0.0,0.0),p(1.0,0.0,1.0),3.0),
            ControlPoint("b",p(10.0,0.0,0.0),p(11.0,0.0,5.0),1.0))
        val checks=listOf(ControlPoint("check",p(20.0,0.0,0.0),p(20.0,0.0,6.0),100.0))
        val r=RegistrationVerticalAlignment.calculate(RegistrationCalculation.Inputs(fit,checks),criteria)!!
        assertEquals(p(0.0,0.0,2.0),r.transform.translation)
        assertEquals(0.0,r.transform.headingDeg,0.0)
        assertEquals(kotlin.math.sqrt(3.0),r.conditionalUpSigmaM!!,1e-12)
        assertEquals(1.0,r.fit.horizontalRmsM,1e-12)
        assertEquals(4.0,r.check!!.verticalRmsM,1e-12)
        assertTrue(r.failures.contains("Fit 3D RMS exceeds limit"))
        assertTrue(r.failures.contains("Maximum check error exceeds limit"))
        val move=RegistrationComposition.delta(ModelPlacement(),r.transform)
        assertEquals(0f,move.eastM,0f);assertEquals(0f,move.northM,0f)
        assertEquals(2f,move.upM,0f);assertEquals(0f,move.yawDeg,0f)
        val editor=PrecisionMoveEditor().apply { lockUp=true }
        assertNull(editor.coupled(ModelMove(),move))
    }
    @Test fun singleControlHasNoConditionalUncertainty() {
        val r=RegistrationVerticalAlignment.calculate(RegistrationCalculation.Inputs(
            listOf(ControlPoint("a",p(0.0,0.0,0.0),p(0.0,0.0,2.0))),emptyList()),criteria)!!
        assertNull(r.conditionalUpSigmaM)
        assertTrue(r.failures.contains("Conditional uncertainty unavailable"))
        assertNull(RegistrationVerticalAlignment.calculate(RegistrationCalculation.Inputs(emptyList(),emptyList()),criteria))
    }
    @Test fun savedVerificationDoesNotRefitOrClaimUncertainty() {
        val input=RegistrationCalculation.Inputs(listOf(ControlPoint("a",p(0.0,0.0,0.0),p(0.0,0.0,2.0))),
            listOf(ControlPoint("check",p(10.0,0.0,0.0),p(10.0,0.0,3.0))))
        val report=RegistrationStoredVerification.report(input,criteria,"Unverified reference")
        assertTrue(report.contains("Fit 3D RMS exceeds limit"))
        assertTrue(report.contains("Check 3D RMS exceeds limit"))
        assertTrue(report.contains("Parameter uncertainty and field tracking accuracy are not verified"))
    }
}
