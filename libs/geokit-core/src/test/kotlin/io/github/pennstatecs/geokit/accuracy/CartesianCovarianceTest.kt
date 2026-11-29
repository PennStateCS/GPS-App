package io.github.pennstatecs.geokit.accuracy
import org.junit.Assert.*
import org.junit.Test

class CartesianCovarianceTest {
    @Test fun equatorialAxes() {
        val c = CartesianCovariance(1.0,4.0,9.0,.2,.3,.4).ecefToEnu(0.0,0.0)
        assertArrayEquals(doubleArrayOf(4.0,.4,.2,.4,9.0,.3,.2,.3,1.0),c.matrix(),1e-12)
    }
    @Test fun roundTrip() {
        val c = CartesianCovariance(1.0,4.0,9.0,.2,.3,.4)
        for (lat in listOf(-90.0,-41.0,0.0,41.0,90.0))
            assertArrayEquals(c.matrix(),c.ecefToEnu(lat,-76.0).enuToEcef(lat,-76.0).matrix(),1e-12)
    }
    @Test fun rejectsNonPsd() {
        assertTrue(runCatching { CartesianCovariance(1.0,1.0,1.0,.9,.9,-.9) }.isFailure)
    }
    @Test fun scaleAndSingular() {
        val c = CartesianCovariance(1.0,1.0,1.0,1.0,1.0,1.0)
        assertEquals(4.0,c.transform(doubleArrayOf(2.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)).xx,1e-12)
        assertEquals(0.0,CartesianCovariance(0.0,0.0,0.0,0.0,0.0,0.0).ecefToEnu(41.0,-76.0).zz,0.0)
    }
}
