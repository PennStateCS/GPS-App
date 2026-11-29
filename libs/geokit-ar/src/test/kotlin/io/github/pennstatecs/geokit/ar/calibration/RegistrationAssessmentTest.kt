package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class RegistrationAssessmentTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    @Test fun fitsKnownHeadingWithoutUsingIndependentChecks() {
        val expected=HeadingTransform(35.0,p(2.0,-3.0,4.0))
        val fit=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,8.0)).mapIndexed { i,v ->
            ControlPoint("fit$i",v,expected.apply(v))
        }
        val check=listOf(ControlPoint("check",p(3.0,3.0),p(99.0,99.0)))
        val r=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(35.0,r.heading!!.transform.headingDeg,1e-9)
        assertEquals(0.0,r.heading!!.fitResiduals.spatialRmsM,1e-9)
        assertTrue(r.assessment.headingCheck!!.spatialRmsM>10)
        assertEquals("check",r.assessment.headingCheck!!.residuals.single().id)
    }
    @Test fun emptyFitDoesNotInvokeSolver() {
        val r=RegistrationAssessment.calculate(emptyList(),emptyList(),.1,RegistrationQuality.Criteria())
        assertNull(r.translation); assertNull(r.heading)
        assertEquals(0,r.fitCount)
    }
}
