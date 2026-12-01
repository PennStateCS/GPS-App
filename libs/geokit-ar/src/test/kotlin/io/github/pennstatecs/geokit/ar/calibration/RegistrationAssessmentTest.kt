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
    @Test fun diagnosticsHonorCallerFloorBelowLibraryDefault() {
        // RMS radius = 0.004 m, well below the public diagnostics' default 0.01 m.
        // Removing any one control leaves a radius > 0.003 m, above the requested 0.001 m.
        val fit=listOf(p(-.004,0.0),p(.004,0.0),p(0.0,-.004),p(0.0,.004))
            .mapIndexed { i,v -> ControlPoint("p$i",v,p(v.eastM+.001,v.northM-.002)) }
        val r=RegistrationAssessment.calculate(fit,emptyList(),.001,RegistrationQuality.Criteria())
        assertEquals(0.0,r.heading!!.transform.headingDeg,1e-9)
        val heading=r.quality.heading!!
        assertNotNull(heading.uncertainty)
        assertEquals(4,heading.heldOut.size)
        assertTrue(heading.heldOut.all { it.residualM!=null && it.residualM<1e-12 && it.reason==null })
        assertNotNull(r.quality.robust)
        assertNull(r.quality.robustUnavailable)
    }

    @Test fun heldOutFitHonorsStricterCallerFloor() {
        // Full network radius sqrt(2/3) m; any two adjacent controls have 0.5 m radius.
        val fit=listOf(p(-1.0,0.0),p(0.0,0.0),p(1.0,0.0))
            .mapIndexed { i,v -> ControlPoint("p$i",v,v) }
        val r=RegistrationAssessment.calculate(fit,emptyList(),.75,RegistrationQuality.Criteria())
        assertNotNull(r.heading)
        val held=r.quality.heading!!.heldOut.associateBy { it.id }
        assertNull(held.getValue("p0").residualM)
        assertNotNull(held.getValue("p0").reason)
        assertEquals(0.0,held.getValue("p1").residualM!!,1e-12)
        assertNull(held.getValue("p2").residualM)
        assertNotNull(held.getValue("p2").reason)
    }

    @Test fun weightedTranslationAndIndependentChecksHaveSeparateRoles() {
        // Hand-derived weighted mean of E translations 1 and 5 with weights 3 and 1: 2 m.
        val fit=listOf(ControlPoint("a",p(0.0,0.0),p(1.0,0.0),3.0),
            ControlPoint("b",p(10.0,0.0),p(15.0,0.0),1.0))
        val checks=listOf(ControlPoint("check",p(20.0,0.0),p(30.0,0.0),10000.0))
        val r=RegistrationAssessment.calculate(fit,checks,.1,RegistrationQuality.Criteria())
        assertEquals(2.0,r.translation!!.transform.translation.eastM,1e-12)
        assertEquals(kotlin.math.sqrt(3.0),r.translation!!.fitResiduals.spatialRmsM,1e-12)
        assertEquals(3.0,r.translation!!.fitResiduals.maxSpatialM,1e-12)
        assertEquals(8.0,r.assessment.translationCheck!!.spatialRmsM,1e-12)
    }

    @Test fun insufficientSpreadDoesNotInventScale() {
        val result=RegistrationAssessment.calculate(listOf(ControlPoint("p",p(1.0,1.0),p(2.0,2.0))),emptyList(),.1,RegistrationQuality.Criteria())
        assertNull(result.horizontalScaleDiscrepancyPpm)
        assertNull(result.scaleDisplacementM(100.0))
    }
}
