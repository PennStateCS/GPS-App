package io.github.pennstatecs.geokit.gnss.accuracy

import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class SolutionQualityClassifierTest {
    @Test fun fixedSolutionRequiresPositiveReportedAccuracy() {
        fun quality(value: Double?, estimated: Boolean = false) =
            SolutionQualityClassifier.classify(RtkStatus.FIX,value,estimated,0.05,1.0)
        for (value in listOf(null,0.0,-1.0,Double.NaN,Double.POSITIVE_INFINITY))
            assertEquals(SolutionQuality.FIX_UNVERIFIED,quality(value))
        assertEquals(SolutionQuality.FIX_UNVERIFIED,quality(0.01,true))
        assertEquals(SolutionQuality.HIGH_ACCURACY,quality(0.05))
        assertEquals(SolutionQuality.ACCURACY_BELOW_TARGET,quality(0.051))
    }
}
