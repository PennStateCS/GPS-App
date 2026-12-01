package io.github.pennstatecs.geokit.ellipsoid
import kotlin.test.*
class TrackPointFilterTest {
    @Test fun acceptsMovementAndWrappedCourse(){
        val p=TrackPointFilter.Point(41.0,-76.0,359.0)
        assertTrue(TrackPointFilter.accept(null,p,0.5,5.0))
        assertFalse(TrackPointFilter.accept(p,TrackPointFilter.Point(41.0,-76.0,1.0),0.5,5.0))
        assertTrue(TrackPointFilter.accept(p,TrackPointFilter.Point(41.0,-76.0,5.0),0.5,5.0))
        assertTrue(TrackPointFilter.accept(p,TrackPointFilter.Point(41.00001,-76.0,null),0.5,5.0))
        assertFalse(TrackPointFilter.accept(p,TrackPointFilter.Point(Double.NaN,-76.0,null),0.5,5.0))
    }
}
