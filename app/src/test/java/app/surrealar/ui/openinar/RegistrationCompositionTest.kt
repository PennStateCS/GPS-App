package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationComposition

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

    /**
     * Hand-derived ground truth, so this test cannot be satisfied by an implementation that
     * confuses the naive `n + t` with the correct `delta_n = Rc*n + t - n`.
     *
     * Nothing here is read from the implementation. Derivation, using the 3-4-5 triangle so every
     * intermediate value terminates (cos 36.86989764584402 deg = 0.8, sin = 0.6):
     *
     *   resolveOffsets(ORIGIN, (1,2,3), 0.5) -> nudge = (1.0, 0.5+2.0, 3.0) = (1.0, 2.5, 3.0)   EUS
     *   ModelTransform.nudge                 -> n_EUS = (1+4, 2.5+6, 3-(-5)) = (5.0, 8.5, 8.0)
     *   n in ENU (east=+x, north=-z, up=+y)  -> (east 5.0, north -8.0, up 8.5)
     *   Rc*n + t, with HeadingTransform.apply(e,n,u) = (c*e+s*n+tE, -s*e+c*n+tN, u+tU):
     *       east  =  0.8*5.0 + 0.6*(-8.0) + 2.0 =  4.0 - 4.8 + 2.0 =   1.2
     *       north = -0.6*5.0 + 0.8*(-8.0) - 3.0 = -3.0 - 6.4 - 3.0 = -12.4
     *       up    =                   8.5 + 4.0 =                     12.5
     *   delta_n = (1.2-5.0, -12.4-(-8.0), 12.5-8.5) = (-3.8, -4.4, +4.0)
     *
     * The naive rule would give (+2.0, -3.0, +4.0): east and north differ by (-5.8, -1.4) m.
     */
    @Test fun deltaMatchesHandDerivedGroundTruth() {
        val placement=ModelPlacement(scale=1f,yawDeg=90f,pitchDeg=0f,rollDeg=0f,
            verticalOffsetM=0.5f,originOffsetXM=1f,originOffsetYM=2f,originOffsetZM=3f,
            placementOrigin=ModelPlacementOrigin.ORIGIN,moveEastM=4f,moveNorthM=-5f,moveUpM=6f)
        val heading=36.86989764584402
        val correction=HeadingTransform(heading,CalibrationPoint(2.0,-3.0,4.0))

        val move=RegistrationComposition.delta(placement,correction)
        assertEquals(-3.8f,move.eastM,1e-5f)
        assertEquals(-4.4f,move.northM,1e-5f)
        assertEquals(4.0f,move.upM,1e-5f)
        assertEquals(-heading.toFloat(),move.yawDeg,1e-4f)
        // Explicitly reject the naive composition.
        assertNotEquals("east must include the Rc*n - n lever-arm term",2.0f,move.eastM,1e-3f)
        assertNotEquals("north must include the Rc*n - n lever-arm term",-3.0f,move.northM,1e-3f)

        val candidate=placement+move
        assertEquals(0.2f,candidate.moveEastM,1e-5f)
        assertEquals(-9.4f,candidate.moveNorthM,1e-5f)
        assertEquals(10.0f,candidate.moveUpM,1e-5f)
        assertEquals(53.13010235415598f,candidate.yawDeg,1e-4f)
        assertEquals(placement.placementOrigin,candidate.placementOrigin)

        // End-to-end: model-local (1,2,3) must land at ENU (-1.8, -11.4, 14.5).
        // cm*q = (-1,2,-3) EUS; Ry(90): (0*(-1)+1*(-3), 2, -1*(-1)+0*(-3)) = (-3,2,1);
        // + n_EUS = (2.0, 10.5, 9.0) -> ENU (2.0, -9.0, 10.5); then Rc*p + t gives:
        //   east = 0.8*2.0 + 0.6*(-9.0) + 2.0 = -1.8
        //   north = -0.6*2.0 + 0.8*(-9.0) - 3.0 = -11.4
        //   up = 10.5 + 4.0 = 14.5
        val bounds=ModelBounds.fromMinMax(-1f,-1f,-1f,1f,1f,1f)
        val after=ResolvedModelTransform(bounds,candidate,1f).toAnchor(Vec3(1f,2f,3f))
        assertEquals(-1.8,after.x.toDouble(),2e-5)
        assertEquals(-11.4,-after.z.toDouble(),2e-5)
        assertEquals(14.5,after.y.toDouble(),2e-5)
    }

    /** Negative headings and the wraparound boundary compose the same way. */
    @Test fun negativeAndWrappedHeadingsCompose() {
        val bounds=ModelBounds.fromMinMax(-4f,-2f,-3f,6f,8f,9f)
        val placement=ModelPlacement(scale=1.3f,yawDeg=24f,pitchDeg=13f,rollDeg=-7f,
            verticalOffsetM=1.2f,originOffsetXM=3f,originOffsetYM=-2f,originOffsetZM=4f,
            placementOrigin=ModelPlacementOrigin.BOTTOM_CENTER,moveEastM=5f,moveNorthM=-6f,moveUpM=7f)
        for (heading in listOf(-0.5,-35.0,-179.9,180.0,-180.0,359.5,-359.5)) {
            val correction=HeadingTransform(heading,CalibrationPoint(-1.0,2.0,-0.5))
            val candidate=placement+RegistrationComposition.delta(placement,correction)
            val before=ResolvedModelTransform(bounds,placement,1.2f)
            val after=ResolvedModelTransform(bounds,candidate,1.2f)
            for (p in listOf(Vec3(0f,0f,0f),Vec3(1f,2f,3f),Vec3(-4f,8f,9f))) {
                val s=before.toAnchor(p)
                val expected=correction.apply(CalibrationPoint(s.x.toDouble(),-s.z.toDouble(),s.y.toDouble()))
                val actual=after.toAnchor(p)
                assertEquals("heading $heading",expected.eastM,actual.x.toDouble(),2e-5)
                assertEquals("heading $heading",expected.northM,-actual.z.toDouble(),2e-5)
                assertEquals("heading $heading",expected.upM,actual.y.toDouble(),2e-5)
            }
        }
    }
}
