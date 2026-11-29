package io.github.pennstatecs.geokit.stats

import org.junit.Assert.*
import org.junit.Test

class RunningHorizontalCovarianceTest {
    @Test fun insufficientSamplesAreUnknown() {
        val s = RunningHorizontalCovariance()
        assertNull(s.meanEastM())
        assertNull(s.meanNorthM())
        assertNull(s.sampleCovariance())
        s.push(3.0, 4.0)
        assertNull(s.sampleCovariance())
        assertEquals(3.0, s.meanEastM()!!, 0.0)
    }

    @Test fun largeOffsetSamplesPreserveCovariance() {
        val s = RunningHorizontalCovariance()
        s.push(6_000_001.0, -5_999_998.0)
        s.push(6_000_002.0, -5_999_996.0)
        s.push(6_000_003.0, -5_999_994.0)
        val c = s.sampleCovariance()!!
        assertEquals(1.0, c.eastVarianceM2, 1e-12)
        assertEquals(4.0, c.northVarianceM2, 1e-12)
        assertEquals(2.0, c.eastNorthCovarianceM2, 1e-12)
        assertEquals(6_000_002.0, s.meanEastM()!!, 1e-12)
        assertEquals(-5_999_996.0, s.meanNorthM()!!, 1e-12)
    }

    @Test fun uncorrelatedAndNegativeCorrelation() {
        val s = RunningHorizontalCovariance()
        for (e in listOf(-1.0, 1.0)) for (n in listOf(-1.0, 1.0)) s.push(e, n)
        assertEquals(0.0, s.sampleCovariance()!!.eastNorthCovarianceM2, 1e-12)
        assertEquals(4.0 / 3.0, s.sampleCovariance()!!.eastVarianceM2, 1e-12)
        s.reset()
        s.push(-1.0, 2.0)
        s.push(1.0, -2.0)
        assertEquals(-4.0, s.sampleCovariance()!!.eastNorthCovarianceM2, 1e-12)
    }

    @Test fun identicalSamplesHaveZeroSpread() {
        val s = RunningHorizontalCovariance()
        repeat(10) { s.push(100.0, 200.0) }
        assertEquals(0.0, s.sampleCovariance()!!.radialRmsM(), 0.0)
    }

    @Test fun invalidSamplesAndOverflowDoNotMutateState() {
        val s = RunningHorizontalCovariance()
        s.push(1.0, 2.0)
        s.push(2.0, 3.0)
        assertTrue(runCatching { s.push(Double.NaN, 0.0) }.isFailure)
        assertTrue(runCatching { s.push(Double.MAX_VALUE, Double.MAX_VALUE) }.isFailure)
        assertEquals(2L, s.count)
        assertEquals(1.5, s.meanEastM()!!, 0.0)
        assertEquals(.5, s.sampleCovariance()!!.eastVarianceM2, 0.0)
        s.reset()
        assertEquals(0L, s.count)
        assertNull(s.sampleCovariance())
    }
}
