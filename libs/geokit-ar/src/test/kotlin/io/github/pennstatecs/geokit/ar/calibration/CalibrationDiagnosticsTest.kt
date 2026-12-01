package io.github.pennstatecs.geokit.ar.calibration
import org.junit.Assert.*
import org.junit.Test

class CalibrationDiagnosticsTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    private fun controls()=listOf(p(-10.0,0.0),p(10.0,0.0),p(0.0,10.0),p(0.0,-10.0)).mapIndexed{i,q->ControlPoint("$i",q,q,100.0)}
    @Test fun uncertaintyGrowsAwayFromControls() {
        val u=CalibrationDiagnostics.uncertainty(controls(),true,true)!!
        assertEquals(.0025,u.propagated(p(0.0,0.0)).xx,1e-12)
        assertTrue(u.propagated(p(100.0,0.0)).yy>u.propagated(p(0.0,0.0)).yy)
        assertEquals(.0025,u.propagated(p(100.0,0.0)).zz,1e-12)
    }
    @Test fun heldOutAndGeometry() {
        assertTrue(CalibrationDiagnostics.leaveOneOut(controls(),true).all{it.residual!!.spatialM<1e-10})
        assertEquals(1.0,CalibrationDiagnostics.geometry(controls()).spreadRatio!!,1e-12)
        assertTrue(CalibrationDiagnostics.leaveOneOut(controls().take(2),true).all{it.residual==null})
    }
    @Test fun robustRefitCannotCrossCallerGeometryFloor() {
        // Initial horizontal RMS radius is about 0.473 m. Downweighting the remote
        // control's vertical residual reduces its leverage below a 0.44 m floor.
        val c=listOf(ControlPoint("a",p(-.05,0.0),p(-.05,0.0)),
            ControlPoint("b",p(.05,0.0),p(.05,0.0)),
            ControlPoint("remote",p(1.0,0.0),p(1.0,0.0,10.0)))
        assertNotNull(ControlPointCalibration.fitHeading(c,.44))
        try {
            CalibrationDiagnostics.robustHeadingWithBaseline(c,.1,50,.44)
            fail("Reweighted geometry must not cross the caller's floor")
        } catch (e:InsufficientControlGeometryException) {
            assertTrue(e.message.orEmpty().contains("spread"))
        }
        val result=RegistrationAssessment.calculate(c,emptyList(),.44,RegistrationQuality.Criteria())
        assertNull(result.quality.robust)
        assertNotNull(result.quality.robustUnavailable)
        // Existing public API retains the original, less restrictive default.
        assertNotNull(CalibrationDiagnostics.robustHeading(c,.1))
    }

    @Test fun singleControlHasNoHeldOutFit() {
        val point=ControlPoint("only",p(1.0,2.0),p(3.0,4.0))
        for(heading in listOf(false,true)) {
            val result=CalibrationDiagnostics.leaveOneOut(listOf(point),heading).single()
            assertEquals("only",result.id)
            assertNull(result.residual)
            assertEquals("No remaining controls",result.unavailableReason)
        }
    }

    @Test fun relativeWeightScalingDoesNotChangeConditionalUncertainty() {
        val points=listOf(
            ControlPoint("a",p(-5.0,0.0),p(-4.9,0.1),1.0),
            ControlPoint("b",p(5.0,0.0),p(5.2,-0.1),2.0),
            ControlPoint("c",p(0.0,8.0),p(-0.1,8.3),3.0),
            ControlPoint("d",p(0.0,-8.0),p(0.2,-7.9),4.0))
        val scaled=points.map { ControlPoint(it.id,it.source,it.target,it.weight*1000.0) }
        val a=CalibrationDiagnostics.uncertainty(points,true,false)!!
        val b=CalibrationDiagnostics.uncertainty(scaled,true,false)!!
        assertEquals(a.transform.headingDeg,b.transform.headingDeg,1e-12)
        assertArrayEquals(a.centredParameterCovariance(),b.centredParameterCovariance(),1e-10)
    }

    @Test fun weightedNetworkGeometryMatchesHandDerivedScatter() {
        // Weighted centroid (1,.75), scatter [[3,-.75],[-.75,1.6875]].
        val c=listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0),2.0),
            ControlPoint("b",p(4.0,0.0),p(4.0,0.0)),
            ControlPoint("c",p(0.0,3.0),p(0.0,3.0)))
        val g=CalibrationDiagnostics.geometry(c)
        val trace=4.6875
        val gap=kotlin.math.sqrt(1.3125*1.3125+4*.75*.75)
        assertEquals(kotlin.math.sqrt(trace),g.rmsRadiusM,1e-12)
        assertEquals(kotlin.math.sqrt((trace+gap)/2),g.majorSpreadM,1e-12)
        assertEquals(kotlin.math.sqrt((trace-gap)/2),g.minorSpreadM,1e-12)
        val scaled=CalibrationDiagnostics.geometry(c.map { ControlPoint(it.id,it.source,it.target,it.weight*1000) })
        assertEquals(g.rmsRadiusM,scaled.rmsRadiusM,1e-12)
        assertEquals(g.spreadRatio!!,scaled.spreadRatio!!,1e-12)
    }

    @Test fun downweightsGrossResidual() {
        val c=controls()+ControlPoint("bad",p(0.0,0.0),p(100.0,100.0),100.0)
        val f=CalibrationDiagnostics.robustHeading(c,.1)
        assertTrue(f.weightMultipliers().last()<.01)
        assertTrue(f.fit.transform.translation.eastM<.1)
    }
}
