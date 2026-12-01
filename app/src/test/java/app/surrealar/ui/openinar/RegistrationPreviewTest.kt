package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationComposition
import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import io.github.pennstatecs.geokit.ar.calibration.*
import io.github.pennstatecs.geokit.ar.model.*
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class RegistrationPreviewTest {
    private val origin=LocalEnu(40.0,-76.0,300.0)
    private val bounds=ModelBounds.fromMinMax(-4f,-2f,-3f,6f,8f,9f)
    private val placement=ModelPlacement(yawDeg=24f,pitchDeg=13f,rollDeg=-7f,
        moveEastM=5f,moveNorthM=-6f,originOffsetXM=2f)
    private val original=ModelMove()
    private val manager=ControlPointCorrespondenceManager("v1","site")
    private fun resolution(p:ModelPlacement)=ModelCoordinateResolution("v1","site",
        ResolvedModelTransform(bounds,p,1f).correctionMatrix(),origin,origin)

    private fun proposal():RegistrationPreview {
        val correction=HeadingTransform(35.0,CalibrationPoint(2.0,-3.0,4.0))
        for ((i,local) in listOf(MeshPoint(0.0,0.0,0.0),MeshPoint(5.0,0.0,0.0),
            MeshPoint(0.0,2.0,5.0)).withIndex()) {
            manager.add("p$i",MeshSnapping.Selection(local,local,0,1.0,0.0,
                MeshSnapping.Snap.VERTEX),correction.apply(resolution(placement).resolve(local)),
                "site",if(i==2) ControlPointCorrespondenceManager.Role.CHECK else ControlPointCorrespondenceManager.Role.FIT)
        }
        val result=RegistrationCalculation.calculate(manager,resolution(placement))
        val fit=requireNotNull(result.heading)
        val candidate=RegistrationComposition.delta(placement,fit.transform)
        return RegistrationPreview(original,candidate,placement,placement+candidate,1f,
            manager.snapshot(),fit.fitResiduals,result.assessment.headingCheck)
    }

    @Test fun verifiesCorrectedRendererAndRejectsOriginal() {
        val p=proposal()
        val verified=p.verify(manager,resolution(p.candidatePlacement))
        assertTrue(verified.matches)
        assertEquals(3,verified.count)
        assertFalse(p.verify(manager,resolution(placement)).matches)
    }

    @Test fun staleInputsAndRoleChangesInvalidateProposal() {
        val p=proposal()
        assertTrue(p.isCurrent(original,placement,1f,manager))
        assertFalse(p.isCurrent(ModelMove(eastM=1f),placement,1f,manager))
        assertFalse(p.isCurrent(original,placement.copy(yawDeg=25f),1f,manager))
        assertFalse(p.isCurrent(original,placement,2f,manager))
        manager.changeRole("p2",ControlPointCorrespondenceManager.Role.FIT)
        assertFalse(p.isCurrent(original,placement,1f,manager))
    }

    @Test fun weightEditInvalidatesPreview() {
        val p=proposal()
        assertTrue(p.isCurrent(original,placement,1f,manager))
        manager.changeWeight("p0",2.0)
        assertFalse(p.isCurrent(original,placement,1f,manager))
    }

    @Test fun applicationIsOneUndoableEditAndLocksRejectCoupledCorrection() {
        val p=proposal()
        val editor=PrecisionMoveEditor()
        editor.lockYaw=true
        assertNull(editor.coupled(original,p.candidate))
        editor.lockYaw=false
        assertFalse(editor.canUndo)
        assertEquals(p.candidate,editor.coupled(original,p.candidate))
        editor.record(original,p.candidate)
        assertEquals(original,editor.undo(p.candidate))
        assertFalse(editor.canUndo)
        assertEquals(p.candidate,editor.redo(original))
    }
}
