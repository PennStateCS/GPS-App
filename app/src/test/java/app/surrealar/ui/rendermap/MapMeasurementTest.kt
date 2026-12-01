package app.surrealar.ui.rendermap

import org.junit.Assert.*
import org.junit.Test

class MapMeasurementTest {
    @Test fun equatorialDegreeHasKnownLengthAndDirection() {
        val r=MapMeasurement.between(MapMeasurement.Position(0.0,0.0),MapMeasurement.Position(0.0,1.0))
        assertEquals(111319.490793,r.distanceM,0.001)
        assertEquals(90.0,r.forwardAzimuth!!,1e-8)
        assertEquals(270.0,r.reverseAzimuth!!,1e-8)
    }
    @Test fun coincidentPointsHaveNoAzimuth() {
        val p=MapMeasurement.Position(41.0,-76.0)
        val r=MapMeasurement.between(p,p)
        assertEquals(0.0,r.distanceM,0.0)
        assertNull(r.forwardAzimuth);assertNull(r.reverseAzimuth)
    }
    @Test fun rejectsNonfinitePositions() {
        assertTrue(runCatching { MapMeasurement.Position(Double.NaN,0.0) }.isFailure)
    }
    @Test fun extremeThumbnailAspectRatioIsBounded() {
        assertEquals(128,app.surrealar.util.ThumbnailBitmaps.boundedSampleSize(65536,16,512))
        assertEquals(1,app.surrealar.util.ThumbnailBitmaps.boundedSampleSize(512,128,512))
    }
}
