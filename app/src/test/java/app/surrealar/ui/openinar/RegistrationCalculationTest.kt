package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class RegistrationCalculationTest {
    private val origin=LocalEnu(40.0,-76.0,300.0)
    private val matrix=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
    private val manager=ControlPointCorrespondenceManager("v1","site")
    private fun resolution(m:FloatArray=matrix)=ModelCoordinateResolution("v1","site",m,origin,origin)
    private fun add(id:String,e:Double,n:Double,target:CalibrationPoint,
        role:ControlPointCorrespondenceManager.Role=ControlPointCorrespondenceManager.Role.FIT) {
        val local=MeshPoint(e,0.0,-n)
        manager.add(id,ModelCorrespondenceGeometry.Selection(local,MeshPoint(999.0,999.0,999.0),
            0,1.0,0.0,ModelCorrespondenceGeometry.Snap.VERTEX),target,"site",role)
    }

    @Test fun translationOnlyAndCheckExcluded() {
        add("a",0.0,0.0,CalibrationPoint(2.0,3.0,4.0))
        add("check",10.0,10.0,CalibrationPoint(900.0,900.0,900.0),ControlPointCorrespondenceManager.Role.CHECK)
        val r=RegistrationCalculation.calculate(manager,resolution())
        assertEquals(1,r.fitCount);assertEquals(1,r.checkCount)
        assertEquals(2.0,r.translation!!.transform.translation.eastM,1e-9)
        assertEquals(3.0,r.translation!!.transform.translation.northM,1e-9)
        assertEquals(4.0,r.translation!!.transform.translation.upM,1e-9)
        assertNull(r.heading);assertNotNull(r.headingUnavailable)
    }

    @Test fun headingRecoversKnownTransformAndUsesCurrentPlacement() {
        val expected=HeadingTransform(35.0,CalibrationPoint(2.0,-3.0,4.0))
        for((i,p) in listOf(0.0 to 0.0,10.0 to 0.0,0.0 to 8.0).withIndex())
            add("p$i",p.first,p.second,expected.apply(CalibrationPoint(p.first,p.second,0.0)))
        val r=RegistrationCalculation.calculate(manager,resolution())
        assertEquals(35.0,r.heading!!.transform.headingDeg,1e-9)
        assertEquals(2.0,r.heading!!.transform.translation.eastM,1e-9)
        assertEquals(-3.0,r.heading!!.transform.translation.northM,1e-9)
        assertEquals(4.0,r.heading!!.transform.translation.upM,1e-9)
        assertEquals(0.0,r.heading!!.fitResiduals.spatialRmsM,1e-9)
        assertTrue(r.sourceGeometry!!.minorSpreadM>0)
        val moved=matrix.copyOf().apply { this[13]=1f }
        val updated=RegistrationCalculation.calculate(manager,resolution(moved))
        assertEquals(3.0,updated.heading!!.transform.translation.upM,1e-9)
    }

    @Test fun shortOrCoincidentGeometryRejectsHeadingButNotTranslation() {
        add("a",0.0,0.0,CalibrationPoint(0.0,0.0,0.0))
        add("b",0.01,0.0,CalibrationPoint(10.0,0.0,0.0))
        val r=RegistrationCalculation.calculate(manager,resolution())
        assertNull(r.heading);assertNotNull(r.translation);assertNotNull(r.headingUnavailable)
        assertEquals(.005,r.sourceGeometry!!.rmsRadiusM,1e-9)
        manager.clear()
        add("a",0.0,0.0,CalibrationPoint(1.0,1.0,0.0))
        add("b",10.0,0.0,CalibrationPoint(1.0,1.0,0.0))
        assertNull(RegistrationCalculation.calculate(manager,resolution()).heading)
    }

    @Test fun independentResidualsAndWarningsRemainSeparateFromFit() {
        add("a",0.0,0.0,CalibrationPoint(2.0,0.0,0.0))
        add("b",10.0,0.0,CalibrationPoint(12.0,0.0,0.0))
        add("check",5.0,5.0,CalibrationPoint(5.0,5.0,0.0),
            ControlPointCorrespondenceManager.Role.CHECK)
        val r=RegistrationCalculation.calculate(manager,resolution())
        val a=r.assessment
        assertEquals(2.0,a.fitBefore!!.spatialRmsM,1e-9)
        assertEquals(0.0,a.checkBefore!!.spatialRmsM,1e-9)
        assertEquals(0.0,r.translation!!.fitResiduals.spatialRmsM,1e-9)
        assertEquals(2.0,a.translationCheck!!.spatialRmsM,1e-9)
        assertEquals(-2.0,a.translationCheck!!.residuals.single().delta.eastM,1e-9)
        assertEquals(2.0,a.headingCheck!!.spatialRmsM,1e-9)
        assertTrue(a.warnings.any { it.contains("worsens check-point") })
    }

    @Test fun noFitControlsDoesNotInvokeSolver() {
        add("a",0.0,0.0,CalibrationPoint(0.0,0.0,0.0),ControlPointCorrespondenceManager.Role.CHECK)
        val r=RegistrationCalculation.calculate(manager,resolution())
        assertEquals(0,r.fitCount);assertEquals(1,r.checkCount)
        assertNull(r.translation);assertNull(r.heading)
    }
}
