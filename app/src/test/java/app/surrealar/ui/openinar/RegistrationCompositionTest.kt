package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import io.github.pennstatecs.geokit.ar.model.*
import org.junit.Assert.*
import org.junit.Test

class RegistrationCompositionTest {
    @Test fun composedRendererMatchesAnchorCorrectionForEveryOrigin() {
        val bounds=ModelBounds.fromMinMax(-4f,-2f,-3f,6f,8f,9f)
        for (origin in ModelPlacementOrigin.entries) {
            val placement=ModelPlacement(scale=1.3f,yawDeg=24f,pitchDeg=13f,rollDeg=-7f,
                verticalOffsetM=1.2f,originOffsetXM=3f,originOffsetYM=-2f,originOffsetZM=4f,
                placementOrigin=origin,moveEastM=5f,moveNorthM=-6f,moveUpM=7f)
            for (heading in listOf(0.0,35.0,-90.0,179.0)) {
                val correction=HeadingTransform(heading,CalibrationPoint(2.0,-3.0,4.0))
                val candidate=placement+RegistrationComposition.delta(placement,correction)
                val before=ResolvedModelTransform(bounds,placement,1.2f)
                val after=ResolvedModelTransform(bounds,candidate,1.2f)
                for (p in listOf(Vec3(0f,0f,0f),Vec3(1f,2f,3f),Vec3(-4f,8f,9f))) {
                    val s=before.toAnchor(p)
                    val expected=correction.apply(CalibrationPoint(s.x.toDouble(),-s.z.toDouble(),s.y.toDouble()))
                    val actual=after.toAnchor(p)
                    assertEquals(expected.eastM,actual.x.toDouble(),2e-5)
                    assertEquals(expected.northM,-actual.z.toDouble(),2e-5)
                    assertEquals(expected.upM,actual.y.toDouble(),2e-5)
                }
                assertEquals(placement.scale,candidate.scale,0f)
                assertEquals(placement.pitchDeg,candidate.pitchDeg,0f)
                assertEquals(placement.rollDeg,candidate.rollDeg,0f)
            }
        }
    }
}
