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

    @Test fun scaleDiscrepancyVisibleEvenWhenRigidResidualPasses() {
        val source=listOf(p(100.0,0.0),p(-100.0,0.0),p(0.0,100.0),p(0.0,-100.0))
        val fit=source.mapIndexed { i,v -> ControlPoint("p$i",v,p(v.eastM/1.001,v.northM/1.001)) }
        val check=listOf(ControlPoint("check",p(200.0,0.0),p(200.0/1.001,0.0)))
        val result=RegistrationAssessment.calculate(fit,check,.1,RegistrationQuality.Criteria())
        assertEquals(.0999000999000999,result.heading!!.fitResiduals.spatialRmsM,1e-12)
        assertEquals(1000.0,result.horizontalScaleDiscrepancyPpm!!,1e-8)
        assertEquals(.1998001998001998,result.scaleDisplacementM(200.0)!!,1e-12)
        assertEquals(0.0,result.heading!!.transform.headingDeg,1e-9)
        val withoutCheck=RegistrationAssessment.calculate(fit,emptyList(),.1,RegistrationQuality.Criteria())
        assertEquals(result.horizontalScaleDiscrepancyPpm,withoutCheck.horizontalScaleDiscrepancyPpm)
    }
    @Test fun insufficientSpreadDoesNotInventScale() {
        val result=RegistrationAssessment.calculate(listOf(ControlPoint("p",p(1.0,1.0),p(2.0,2.0))),emptyList(),.1,RegistrationQuality.Criteria())
        assertNull(result.horizontalScaleDiscrepancyPpm)
        assertNull(result.scaleDisplacementM(100.0))
    }
}
