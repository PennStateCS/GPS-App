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
    @Test fun downweightsGrossResidual() {
        val c=controls()+ControlPoint("bad",p(0.0,0.0),p(100.0,100.0),100.0)
        val f=CalibrationDiagnostics.robustHeading(c,.1)
        assertTrue(f.weightMultipliers().last()<.01)
        assertTrue(f.fit.transform.translation.eastM<.1)
    }
}
