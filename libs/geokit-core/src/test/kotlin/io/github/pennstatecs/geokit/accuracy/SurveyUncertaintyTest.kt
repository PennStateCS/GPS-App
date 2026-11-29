package io.github.pennstatecs.geokit.accuracy
import org.junit.Assert.*
import org.junit.Test
import io.github.pennstatecs.geokit.ellipsoid.*
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.datum.CoordinateEpoch

class SurveyUncertaintyTest {
    @Test fun identityDatum() {
        val c=CartesianCovariance(1.0,2.0,3.0,.1,.2,.3)
        val p=GeodeticPosition(41.0,-76.0,100.0)
        val d=GeodeticDatum.WGS84_ITRF2014
        assertArrayEquals(c.matrix(),SurveyUncertainty.datum(d,d,p,2026.0,c,CartesianCovariance(0.0,0.0,0.0,0.0,0.0,0.0)).matrix(),1e-7)
    }
    @Test fun derivativeOfKnownLocalMap() {
        val p=GeodeticPosition(41.0,-76.0,100.0)
        val f=LocalEnu(p.latDeg,p.lonDeg,p.heightM)
        val j=SurveyUncertainty.jacobian(p,Ellipsoid.WGS84,.5){q->
            val v=f.toEnu(q.latDeg,q.lonDeg,q.heightM)
            doubleArrayOf(2*v[0]+v[1],3*v[1],v[2])
        }
        assertArrayEquals(doubleArrayOf(2.0,1.0,0.0,0.0,3.0,0.0,0.0,0.0,1.0),j,1e-7)
    }
    @Test fun sharedErrorsCancel() {
        val c=CartesianCovariance(1.0,2.0,3.0,0.0,0.0,0.0)
        assertArrayEquals(DoubleArray(9),SurveyUncertainty.difference(c,c,c.matrix()).matrix(),1e-12)
        assertEquals(2.0,SurveyUncertainty.difference(c,c,null).xx,0.0)
        assertTrue(runCatching{SurveyUncertainty.difference(c,c,DoubleArray(9){100.0})}.isFailure)
    }
}
