package io.github.pennstatecs.geokit.stats
import org.junit.Assert.*
import org.junit.Test

class WeightedLeastSquaresTest {
    @Test fun exactLine() {
        val f=WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0,0.0),doubleArrayOf(1.0,1.0),doubleArrayOf(1.0,2.0)),doubleArrayOf(2.0,5.0,8.0),doubleArrayOf(1.0,2.0,3.0))
        assertArrayEquals(doubleArrayOf(2.0,3.0),f.parameters(),1e-12)
        assertEquals(0.0,f.weightedRms,1e-12)
        assertEquals(1,f.degreesOfFreedom)
    }
    @Test fun weightedMean() {
        val f=WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0),doubleArrayOf(1.0)),doubleArrayOf(0.0,10.0),doubleArrayOf(3.0,1.0))
        assertEquals(2.5,f.parameters()[0],1e-12)
        assertArrayEquals(doubleArrayOf(-2.5,7.5),f.residuals(),1e-12)
        assertEquals(kotlin.math.sqrt(18.75),f.weightedRms,1e-12)
        f.parameters()[0]=99.0
        assertEquals(2.5,f.parameters()[0],1e-12)
    }
    @Test fun rankAndWeights() {
        assertTrue(runCatching { WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0,2.0),doubleArrayOf(2.0,4.0)),doubleArrayOf(1.0,2.0),doubleArrayOf(1.0,1.0)) }.isFailure)
        assertTrue(runCatching { WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0)),doubleArrayOf(1.0),doubleArrayOf(0.0)) }.isFailure)
    }
}
