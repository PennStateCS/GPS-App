package app.surrealar.gnss.bus

import org.junit.Assert.*
import org.junit.Test

class FixPublicationRateTest {
    @Test fun countsPublishedIntervalsNotNmeaOrUiUpdates(){
        val rate=FixPublicationRate()
        assertNull(rate.record(0))
        for(i in 1..9)assertNull(rate.record(i*200L))
        assertEquals(5.0,rate.record(2000)!!,1e-12)
        for(i in 1..3)assertNull(rate.record(2000+i*500L))
        assertEquals(2.0,rate.record(4000)!!,1e-12)
    }
    @Test fun resetAndClockRegressionDiscardOldWindow(){
        val rate=FixPublicationRate()
        rate.record(1000);rate.record(1500);rate.reset()
        assertNull(rate.record(5000))
        assertNull(rate.record(4000))
        assertEquals(.5,rate.record(6000)!!,1e-12)
    }
}
