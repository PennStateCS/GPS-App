package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class SurveyReferenceControllerTest {
    private val anchor = CoordinateEntity(id="anchor",name="Anchor",latitude=40.0,longitude=-76.0,
        altitude=0.0,timestamp=1L,icon="pin",color=0,provider=Provider.EXTERNAL_TCP,
        captureMethod="external_gnss",horizontalAccuracyM=.02,verticalAccuracyM=.03,
        sourceFrame=FrameTokens.WGS84_AS_ITRF2014,coordinateEpoch=2026.5)
    private val reference=anchor.copy(id="ref",name="Reference",altitude=2.0)
    private val hit=MeshSnapping.Selection(MeshPoint(1.0,2.0,3.0),
        MeshPoint(99.0,99.0,99.0),0,1.0,0.0,MeshSnapping.Snap.VERTEX)

    @Test fun pairsSurveyHeightNotTrackingOrOrthometricHeight() {
        val c=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        c.pair(hit,reference.copy(altitudeMsl=100.0),ControlPointCorrespondenceManager.Role.CHECK)
        val p=c.manager.snapshot().single()
        assertEquals(2.0,p.target.upM,1e-6)
        assertEquals(0.0,p.target.eastM,1e-6)
        assertEquals(ControlPointCorrespondenceManager.Role.CHECK,p.role)
    }

    @Test fun rejectsMissingProvenanceAndInvalidQuality() {
        val c=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        for (p in listOf(reference.copy(sourceFrame=null),reference.copy(coordinateEpoch=null),
            reference.copy(coordinateEpoch=2026.6),reference.copy(altitude=Double.NaN),
            reference.copy(crsEpsg=6319),reference.copy(provider=Provider.INTERNAL),
            reference.copy(horizontalAccuracyM=null),reference.copy(verticalAccuracyM=999.0),
            reference.copy(captureMethod="manual"))) assertNotNull(c.issue(p))
        assertNull(c.issue(reference))
    }

    @Test fun shortEpochGapRequiresAcknowledgementAndLargeGapIsRejected() {
        val c=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        val recent=reference.copy(coordinateEpoch=2026.5+1.0/366.0)
        assertNull(c.issue(recent))
        assertEquals(1.0,c.epochGapDays(recent),1e-8)
        try { c.pair(hit,recent,ControlPointCorrespondenceManager.Role.FIT); fail("Expected acknowledgement") }
        catch (_: IllegalArgumentException) {}
        assertTrue(c.manager.snapshot().isEmpty())
        c.pair(hit,recent,ControlPointCorrespondenceManager.Role.FIT,acknowledgeStaticEpoch=true)
        assertNotNull(c.issue(reference.copy(coordinateEpoch=2026.5+8.0/366.0)))
        assertTrue(c.changeRole(recent.id,ControlPointCorrespondenceManager.Role.CHECK))
        assertEquals(ControlPointCorrespondenceManager.Role.CHECK,c.manager.snapshot().single().role)
        assertTrue(c.remove(recent.id))
        assertNull(c.reference(recent.id))
        assertTrue(c.isCurrent(anchor,"v1",AltitudePolicy.STORED,emptyList()))
        c.pair(hit,reference,ControlPointCorrespondenceManager.Role.FIT)
        c.clear()
        assertTrue(c.manager.snapshot().isEmpty())
        assertNull(c.reference(reference.id))
    }

    @Test fun invalidatesEditedOrDeletedReferencesAndTerrainMode() {
        val c=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        c.pair(hit,reference,ControlPointCorrespondenceManager.Role.FIT)
        assertTrue(c.isCurrent(anchor,"v1",AltitudePolicy.STORED,listOf(reference)))
        assertFalse(c.isCurrent(anchor,"v1",AltitudePolicy.STORED,emptyList()))
        assertFalse(c.isCurrent(anchor,"v1",AltitudePolicy.STORED,listOf(reference.copy(altitude=3.0))))
        assertFalse(c.isCurrent(anchor,"v2",AltitudePolicy.STORED,listOf(reference)))
        assertFalse(c.isCurrent(anchor,"v1",AltitudePolicy.TERRAIN,listOf(reference)))
        try { SurveyReferenceController(anchor,"v1",AltitudePolicy.TERRAIN); fail("Expected rejection") }
        catch (_: IllegalArgumentException) {}
    }
}
