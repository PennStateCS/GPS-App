package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class RegistrationQualityTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    private fun control(id:String,e:Double,n:Double,error:Double=0.0)=
        ControlPoint(id,p(e,n),p(e+2.0+error,n-1.0))
    private fun quality(fit:List<ControlPoint>,check:List<ControlPoint> = emptyList(),
        criteria:RegistrationQuality.Criteria=RegistrationQuality.Criteria()):RegistrationQuality.Result {
        val heading=try { ControlPointCalibration.fitHeading(fit,.1) }
            catch(_:InsufficientControlGeometryException){null}
        return RegistrationQuality.calculate(fit,check,ControlPointCalibration.fitTranslation(fit),heading,.1,criteria)
    }
    @Test fun onePointHasNoResidualBasedUncertainty() {
        val q=quality(listOf(control("a",0.0,0.0)))
        assertNull(q.translation!!.uncertainty)
        assertNull(q.translation!!.heldOut.single().residualM)
        assertTrue(q.translation!!.failures.any{it.contains("uncertainty")})
        assertNull(q.robust)
    }
    @Test fun propagatedHeadingUncertaintyIncreasesFarFromControls() {
        val fit=listOf(control("a",-5.0,-5.0,.02),control("b",5.0,-5.0,-.02),
            control("c",5.0,5.0,.03),control("d",-5.0,5.0,-.01))
        val q=quality(fit)
        val u=requireNotNull(q.heading!!.uncertainty)
        assertTrue(u.headingDeg!!>0.0)
        assertTrue(RegistrationQuality.at(u,p(100.0,100.0)).spatial>u.centroid.spatial)
        assertEquals(4,q.heading!!.heldOut.size)
    }
    @Test fun robustDownweightsCandidateAndChecksStayIndependent() {
        val fit=listOf(control("a",-5.0,-5.0),control("b",5.0,-5.0),
            control("c",5.0,5.0),control("d",-5.0,5.0),control("bad",0.0,0.0,2.0))
        val check=listOf(control("check",2.0,2.0))
        val q=quality(fit,check)
        val robust=requireNotNull(q.robust)
        assertTrue(robust.converged)
        assertTrue(robust.multipliers.getValue("bad")<.2)
        assertFalse(robust.multipliers.containsKey("check"))
        assertEquals(5,robust.fit.fitResiduals.residuals.size)
        assertEquals("check",robust.check!!.residuals.single().id)
        assertTrue(robust.failures.any{it.contains("uncertainty")})
    }
    @Test fun directQualityApiRejectsOverlappingIdentifiers() {
        val fit=listOf(control("a",0.0,0.0),control("b",10.0,0.0))
        try {
            quality(fit,listOf(control("a",30.0,30.0)))
            fail("Fit and check identifiers must be distinct")
        } catch(e:IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("distinct"))
        }
    }
    @Test fun configuredLimitsDetectBadCheck() {
        val fit=listOf(control("a",0.0,0.0),control("b",10.0,0.0),control("c",0.0,10.0))
        val q=quality(fit,listOf(control("check",3.0,3.0,1.0)),
            RegistrationQuality.Criteria(maxCheckRmsM=.05,maxCheckPointM=.1,minChecks=2,enforce=true))
        assertTrue(q.criteria.enforce)
        assertTrue(q.heading!!.failures.contains("Too few independent checks"))
        assertTrue(q.heading!!.failures.contains("Check 3D RMS exceeds limit"))
        assertTrue(q.heading!!.failures.contains("Maximum check error exceeds limit"))
    }
}
