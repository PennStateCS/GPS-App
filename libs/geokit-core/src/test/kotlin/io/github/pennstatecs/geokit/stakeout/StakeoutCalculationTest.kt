package io.github.pennstatecs.geokit.stakeout
import kotlin.test.*
class StakeoutCalculationTest {
    @Test fun proximityAndCutFill(){
        val r=StakeoutCalculation.calculate(41.0,-76.0,41.0,-76.0,0.1,0.03,true,0.1)
        assertEquals(StakeoutStatus.AT_TARGET,r.status)
        assertEquals(StakeoutConfidence.Assessment.RADIUS_FITS,r.confidence)
        assertNull(r.measurement.forwardAzimuth)
        assertEquals(StakeoutCalculation.CutFill.FILL,StakeoutCalculation.cutFill(0.01))
        assertEquals(StakeoutCalculation.CutFill.CUT,StakeoutCalculation.cutFill(-0.01))
        assertEquals(StakeoutCalculation.CutFill.SAME_HEIGHT,StakeoutCalculation.cutFill(0.0))
        assertEquals(StakeoutCalculation.CutFill.UNAVAILABLE,StakeoutCalculation.cutFill(null))
    }
}
