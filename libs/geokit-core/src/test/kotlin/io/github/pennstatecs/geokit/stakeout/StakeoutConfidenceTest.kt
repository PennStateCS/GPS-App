package io.github.pennstatecs.geokit.stakeout

import kotlin.test.Test
import kotlin.test.assertEquals
import io.github.pennstatecs.geokit.stakeout.StakeoutConfidence.Assessment.*

class StakeoutConfidenceTest {
    @Test fun geometricRadiusAndUnknownCases(){
        assertEquals(RADIUS_FITS,StakeoutConfidence.assess(0.03,0.10,0.04,true))
        assertEquals(RADIUS_EXTENDS_OUTSIDE,StakeoutConfidence.assess(0.08,0.10,0.04,true))
        assertEquals(PROXIMITY_ONLY,StakeoutConfidence.assess(0.03,0.10,0.01,false))
        assertEquals(PROXIMITY_ONLY,StakeoutConfidence.assess(0.03,0.10,Double.NaN,true))
        assertEquals(OUTSIDE_TOLERANCE,StakeoutConfidence.assess(0.11,0.10,0.01,true))
        assertEquals(UNAVAILABLE,StakeoutConfidence.assess(null,0.10,0.01,true))
        assertEquals(RADIUS_FITS,StakeoutConfidence.assess(0.125,0.25,0.125,true))
    }
}
