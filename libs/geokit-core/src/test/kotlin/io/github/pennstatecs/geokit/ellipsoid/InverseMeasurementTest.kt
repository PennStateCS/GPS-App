package io.github.pennstatecs.geokit.ellipsoid

import kotlin.test.*

class InverseMeasurementTest {
    @Test fun equatorAndCoincident() {
        val r=Geodesic.inverseMeasurement(0.0,0.0,0.0,1.0)
        assertEquals(111319.490793,r.distanceM,0.001)
        assertEquals(90.0,r.forwardAzimuth!!,1e-9)
        assertEquals(270.0,r.reverseAzimuth!!,1e-9)
        assertEquals(0.0,r.northM,1e-8)
        assertNull(Geodesic.inverseMeasurement(41.0,-76.0,41.0,-76.0).reverseAzimuth)
    }
    @Test fun reverseMatchesIndependentInverse() {
        val r=Geodesic.inverseMeasurement(40.0,-76.0,42.0,-74.0)
        assertEquals(Geodesic.initialBearingDeg(42.0,-74.0,40.0,-76.0),r.reverseAzimuth!!,1e-9)
    }
}
