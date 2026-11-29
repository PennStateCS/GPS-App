package io.github.pennstatecs.geokit.stats
import org.junit.Assert.*
import org.junit.Test

class WeightedCartesianStatisticsTest {
    @Test fun weightedMeanAndSpread() {
        val s=WeightedCartesianStatistics()
        assertNull(s.meanM())
        s.push(6000000.0,0.0,0.0,3.0)
        assertNull(s.sampleCovariance())
        s.push(6000010.0,20.0,-10.0,1.0)
        assertArrayEquals(doubleArrayOf(6000002.5,5.0,-2.5),s.meanM()!!,1e-9)
        assertEquals(18.75,s.populationCovariance()!!.xx,1e-10)
        assertEquals(50.0,s.sampleCovariance()!!.xx,1e-10)
        assertEquals(-100.0,s.sampleCovariance()!!.yz,1e-10)
        assertEquals(1.6,s.effectiveSampleSize()!!,1e-12)
    }
    @Test fun rescalingAndReset() {
        val a=WeightedCartesianStatistics();val b=WeightedCartesianStatistics()
        for(i in 1..5){a.push(i.toDouble(),2.0*i,3.0*i,i.toDouble());b.push(i.toDouble(),2.0*i,3.0*i,i*1e200)}
        assertArrayEquals(a.sampleCovariance()!!.matrix(),b.sampleCovariance()!!.matrix(),1e-12)
        assertTrue(runCatching{a.push(0.0,0.0,0.0,0.0)}.isFailure)
        assertEquals(5L,a.count)
        a.reset();assertNull(a.populationCovariance())
    }
}
