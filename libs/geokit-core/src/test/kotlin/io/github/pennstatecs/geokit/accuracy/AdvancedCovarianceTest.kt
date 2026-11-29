package io.github.pennstatecs.geokit.accuracy
import io.github.pennstatecs.geokit.stats.*
import org.junit.Assert.*
import org.junit.Test

class AdvancedCovarianceTest {
    @Test fun gaussianSphere() {
        val e=CartesianCovariance(1.0,1.0,1.0,0.0,0.0,0.0).confidenceEllipsoid(.95)
        assertArrayEquals(DoubleArray(3){2.7954834829151074},e.semiAxesM(),1e-10)
    }
    @Test fun rankOneAndDirections() {
        val e=CartesianCovariance(1.0,1.0,1.0,1.0,1.0,1.0).confidenceEllipsoid(.95)
        assertEquals(2.7954834829151074*kotlin.math.sqrt(3.0),e.semiAxesM()[0],1e-10)
        assertEquals(0.0,e.semiAxesM()[2],1e-7)
        val d=e.directions()
        assertEquals(1.0,(0..2).sumOf{d[it]*d[it]},1e-12)
    }
    @Test fun running3d() {
        val a=RunningCartesianCovariance()
        assertNull(a.sampleCovariance())
        for(i in 1..3)a.push(6e6+i,2.0*i,-3.0*i)
        val c=a.sampleCovariance()!!
        assertEquals(1.0,c.xx,1e-12); assertEquals(4.0,c.yy,1e-12)
        assertEquals(9.0,c.zz,1e-12); assertEquals(-6.0,c.yz,1e-12)
    }
    @Test fun parameterCovariance() {
        val f=WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0),doubleArrayOf(1.0)),doubleArrayOf(0.0,2.0),doubleArrayOf(1.0,1.0))
        assertEquals(.5,f.knownVarianceCovariance()[0],1e-12)
        assertEquals(1.0,f.estimatedParameterCovariance()!![0],1e-12)
        val exact=WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0)),doubleArrayOf(2.0),doubleArrayOf(1.0))
        assertNull(exact.estimatedParameterCovariance())
    }
}
