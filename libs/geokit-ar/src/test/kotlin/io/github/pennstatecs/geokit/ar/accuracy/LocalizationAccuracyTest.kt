package io.github.pennstatecs.geokit.ar.accuracy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizationAccuracyTest {

    private val invalid = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1, -5.0)

    @Test
    fun validity() {
        assertTrue(LocalizationAccuracy.isValid(0.0))
        assertTrue(LocalizationAccuracy.isValid(2.5))
        for (x in invalid) assertFalse("$x", LocalizationAccuracy.isValid(x))
    }

    @Test
    fun meets() {
        assertTrue(LocalizationAccuracy.meets(5.0, 5.0))
        assertTrue(LocalizationAccuracy.meets(0.0, 5.0))
        assertFalse(LocalizationAccuracy.meets(5.01, 5.0))
        for (x in invalid) {
            assertFalse("acc=$x", LocalizationAccuracy.meets(x, 5.0))
            assertFalse("limit=$x", LocalizationAccuracy.meets(1.0, x))
        }
    }

    @Test
    fun materialImprovement() {
        assertTrue(LocalizationAccuracy.isMaterialImprovement(1.5, 0.3, 0.5, 0.3))
        assertTrue(LocalizationAccuracy.isMaterialImprovement(4.0, 2.0, 0.5, 0.3))     // exactly half
        assertFalse(LocalizationAccuracy.isMaterialImprovement(4.0, 2.1, 0.5, 0.3))    // not halved
        assertFalse(LocalizationAccuracy.isMaterialImprovement(0.4, 0.2, 0.5, 0.3))    // halved, too small
        assertFalse(LocalizationAccuracy.isMaterialImprovement(2.0, 3.0, 0.5, 0.3))    // worse
    }

    @Test
    fun invalidEstimatesNeverImprove() {
        for (x in invalid) {
            assertFalse("after=$x", LocalizationAccuracy.isMaterialImprovement(10.0, x, 0.5, 0.3))
            assertFalse("before=$x", LocalizationAccuracy.isMaterialImprovement(x, 1.0, 0.5, 0.3))
        }
        // Both negative used to satisfy after <= before*ratio and before - after >= margin.
        assertFalse(LocalizationAccuracy.isMaterialImprovement(-2.0, -5.0, 0.5, 0.3))
    }

    @Test
    fun badParametersNeverImprove() {
        for (r in listOf(Double.NaN, Double.POSITIVE_INFINITY, 0.0, -0.5))
            assertFalse("ratio=$r", LocalizationAccuracy.isMaterialImprovement(10.0, 1.0, r, 0.3))
        for (m in invalid)
            assertFalse("margin=$m", LocalizationAccuracy.isMaterialImprovement(10.0, 1.0, 0.5, m))
    }
}
