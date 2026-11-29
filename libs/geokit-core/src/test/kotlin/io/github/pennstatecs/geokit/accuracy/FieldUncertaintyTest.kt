package io.github.pennstatecs.geokit.accuracy
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class FieldUncertaintyTest {
    @Test fun antennaAndVerticalPole() {
        assertEquals(.05,PoleUncertainty.antennaHeightSigmaM(.03,.04),1e-12)
        val c=PoleUncertainty.verticalPole(2.0,.01,1.0,2.0)
        assertEquals((2*PI/180).pow(2),c.xx,1e-12)
        assertEquals((4*PI/180).pow(2),c.yy,1e-12)
        assertEquals(.0001,c.zz,1e-12)
    }
    @Test fun tiltedPoleLengthOnly() {
        val c=PoleUncertainty.tiltedPole(2.0,90.0,90.0,.1,0.0,0.0)
        assertEquals(.01,c.xx,1e-12)
        assertEquals(0.0,c.yy,1e-12)
    }
    @Test fun northwardStakeout() {
        val r=StakeoutErrorPropagation.local(0.0,10.0,HorizontalCovariance(.04,.09,0.0))
        assertEquals(0.0,r.bearingDeg!!,1e-12)
        assertEquals(.3,r.distanceSigmaM!!,1e-12)
        assertEquals(Math.toDegrees(.02),r.bearingSigmaDeg!!,1e-12)
        assertTrue(r.linearizationReliable)
        assertNull(StakeoutErrorPropagation.local(0.0,0.0,HorizontalCovariance(.04,.09,0.0)).bearingSigmaDeg)
        assertFalse(StakeoutErrorPropagation.local(.01,0.0,HorizontalCovariance(.04,.09,0.0)).linearizationReliable)
    }
}
