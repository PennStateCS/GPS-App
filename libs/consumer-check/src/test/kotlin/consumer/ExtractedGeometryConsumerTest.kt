package consumer

import io.github.pennstatecs.geokit.ellipsoid.WrappedGeographicBounds
import io.github.pennstatecs.geokit.heading.HeadingMath
import io.github.pennstatecs.geokit.ar.calibration.*
import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.model.PlacementInspection
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaStreamStatistics
import org.junit.Assert.*
import org.junit.Test

class ExtractedGeometryConsumerTest {
    @Test fun publicApisAvailableFromPublishedArtifacts() {
        assertEquals(2.0,HeadingMath.angularDistanceDeg(359.0,1.0),0.0)
        assertEquals(2.0,WrappedGeographicBounds.fromPoints(listOf(0.0 to 179.0,0.0 to -179.0))!!.widthDeg,0.0)
        assertEquals(90f,PrecisionAlignment.pivotTurn(90.0,1.0,0.0).yawDeg,0f)
        val origin=LocalEnu(40.0,-76.0,300.0)
        val p=ModelSurveyTransform(ArFrames.identity(),origin,origin).resolve(1.0,2.0,3.0)
        assertEquals(-3.0,p.northM,0.0)
        val result=RegistrationAssessment.calculate(listOf(ControlPoint("p",p,p)),emptyList(),.1,RegistrationQuality.Criteria())
        assertEquals(0.0,result.translation!!.fitResiduals.spatialRmsM,0.0)
        assertEquals(PlacementInspection.Contact.ON_REFERENCE,PlacementInspection.inspect(0.0,1.0,0.0,.02,.02).contact)
        val mesh=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,2.0,0.0,0.0,0.0,2.0,0.0),intArrayOf(0,1,2))
        val hit=MeshSnapping(mesh).select(ArFrames.identity(),MeshRay(MeshPoint(.5,.5,2.0),MeshPoint(0.0,0.0,-1.0)),MeshSnapping.Snap.SURFACE,0.0)
        assertNotNull(hit)
        val stats=NmeaStreamStatistics(setOf("GGA"))
        stats.add("garbage",7)
        assertEquals(1L,stats.malformed)
    }
}
