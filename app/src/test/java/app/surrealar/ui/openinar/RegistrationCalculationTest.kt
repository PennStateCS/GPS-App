package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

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
        manager.add(id,MeshSnapping.Selection(local,MeshPoint(999.0,999.0,999.0),
            0,1.0,0.0,MeshSnapping.Snap.VERTEX),target,"site",role)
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
        // Targets 6 mm apart: above ControlPointCorrespondenceManager's 1 mm duplicate floor
        // (so add() admits them) but far below MIN_HEADING_RADIUS_M, so the TARGET frame still has
        // no observable heading geometry even though the source baseline is 10 m.
        add("a",0.0,0.0,CalibrationPoint(1.0,1.0,0.0))
        add("b",10.0,0.0,CalibrationPoint(1.0,1.006,0.0))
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

    /**
     * The solve runs on a background dispatcher, so it must read a snapshot rather than the live
     * correspondence manager. These pin that the snapshot is a real copy: mutating the manager
     * afterwards cannot change a computation already in flight, and cannot change its result.
     */
    @Test fun snapshotIsolatesTheComputationFromLaterManagerMutation() {
        val expected=HeadingTransform(35.0,CalibrationPoint(2.0,-3.0,4.0))
        for((i,p) in listOf(0.0 to 0.0,10.0 to 0.0,0.0 to 8.0).withIndex())
            add("p$i",p.first,p.second,expected.apply(CalibrationPoint(p.first,p.second,0.0)))
        val inputs=RegistrationCalculation.snapshot(manager,resolution())
        assertEquals(3,inputs.fit.size)
        assertEquals(0,inputs.check.size)
        val before=RegistrationCalculation.calculate(inputs)

        // Mutate the live manager in every way the UI can between snapshot and publication.
        add("late",4.0,4.0,expected.apply(CalibrationPoint(4.0,4.0,0.0)))
        manager.changeRole("p0",ControlPointCorrespondenceManager.Role.CHECK)
        manager.remove("p1")

        assertEquals(3,inputs.fit.size)
        val after=RegistrationCalculation.calculate(inputs)
        assertEquals(before.fitCount,after.fitCount)
        assertEquals(before.checkCount,after.checkCount)
        assertEquals(before.heading!!.transform.headingDeg,after.heading!!.transform.headingDeg,0.0)
        assertEquals(35.0,after.heading!!.transform.headingDeg,1e-9)
        // And the live manager really did change, so the test is not vacuous.
        assertNotEquals(3,RegistrationCalculation.snapshot(manager,resolution()).fit.size)
    }

    @Test fun snapshotThenCalculateMatchesTheOneStepForm() {
        val expected=HeadingTransform(-20.0,CalibrationPoint(1.0,2.0,-0.5))
        for((i,p) in listOf(0.0 to 0.0,6.0 to 1.0,1.0 to 7.0,5.0 to 5.0).withIndex())
            add("q$i",p.first,p.second,expected.apply(CalibrationPoint(p.first,p.second,0.0)))
        add("chk",9.0,9.0,expected.apply(CalibrationPoint(9.0,9.0,0.0)),
            ControlPointCorrespondenceManager.Role.CHECK)
        val direct=RegistrationCalculation.calculate(manager,resolution())
        val staged=RegistrationCalculation.calculate(RegistrationCalculation.snapshot(manager,resolution()))
        assertEquals(direct.fitCount,staged.fitCount)
        assertEquals(direct.checkCount,staged.checkCount)
        assertEquals(direct.heading!!.transform.headingDeg,staged.heading!!.transform.headingDeg,0.0)
        assertEquals(direct.translation!!.transform.translation.eastM,
            staged.translation!!.transform.translation.eastM,0.0)
        assertEquals(direct.assessment.warnings,staged.assessment.warnings)
    }

    @Test fun snapshotListsAreUnmodifiable() {
        add("a",0.0,0.0,CalibrationPoint(2.0,3.0,4.0))
        val inputs=RegistrationCalculation.snapshot(manager,resolution())
        assertTrue(runCatching {
            (inputs.fit as MutableList<io.github.pennstatecs.geokit.ar.calibration.ControlPoint>).clear()
        }.isFailure)
    }
}
