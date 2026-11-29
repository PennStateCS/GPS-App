package io.github.pennstatecs.geokit.accuracy

import org.junit.Assert.*
import org.junit.Test

class HorizontalCovarianceTest {
    @Test fun circular95PercentEllipse() {
        val c = HorizontalCovariance(4.0, 4.0, 0.0)
        val e = c.confidenceEllipse(0.95)
        // chi-square(2) 95th percentile = 5.99146454710798
        assertEquals(4.895493661361633, e.semiMajorM, 1e-12)
        assertEquals(e.semiMajorM, e.semiMinorM, 1e-12)
        assertNull(e.majorBearingDeg)
        assertEquals(kotlin.math.sqrt(8.0), c.radialRmsM(), 1e-12)
    }

    @Test fun axisAlignedEllipse() {
        val east = HorizontalCovariance(9.0, 1.0, 0.0).confidenceEllipse(.95)
        assertEquals(7.343240492042449, east.semiMajorM, 1e-12)
        assertEquals(2.447746830680816, east.semiMinorM, 1e-12)
        assertEquals(90.0, east.majorBearingDeg!!, 1e-12)
        assertEquals(0.0, HorizontalCovariance(1.0, 9.0, 0.0).confidenceEllipse(.95).majorBearingDeg!!, 1e-12)
    }

    @Test fun correlatedAxesHaveCorrectBearingAndEigenvalues() {
        val a = HorizontalCovariance(5.0, 5.0, 4.0).confidenceEllipse(.95)
        assertEquals(45.0, a.majorBearingDeg!!, 1e-12)
        assertEquals(7.343240492042449, a.semiMajorM, 1e-12)
        assertEquals(2.447746830680816, a.semiMinorM, 1e-12)
        assertEquals(135.0, HorizontalCovariance(5.0, 5.0, -4.0).confidenceEllipse(.95).majorBearingDeg!!, 1e-12)
    }

    @Test fun singularAndZeroCovariance() {
        assertEquals(0.0, HorizontalCovariance(4.0, 9.0, 6.0).confidenceEllipse(.95).semiMinorM, 0.0)
        val e = HorizontalCovariance(0.0, 0.0, 0.0).confidenceEllipse(.95)
        assertEquals(0.0, e.semiMajorM, 0.0)
        assertEquals(0.0, e.semiMinorM, 0.0)
        assertNull(e.majorBearingDeg)
    }

    @Test fun invalidCovarianceAndConfidenceRejected() {
        for (x in listOf(Double.NaN, Double.POSITIVE_INFINITY, -1.0)) {
            assertTrue(runCatching { HorizontalCovariance(x, 1.0, 0.0) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { HorizontalCovariance(1.0, 1.0, 1.1) }.isFailure)
        assertTrue(runCatching { HorizontalCovariance(0.0, 1.0, .1) }.isFailure)
        for (p in listOf(0.0, 1.0, Double.NaN, Double.POSITIVE_INFINITY, -0.1)) {
            assertTrue(runCatching { HorizontalCovariance(1.0, 1.0, 0.0).confidenceEllipse(p) }.isFailure)
        }
    }

    @Test fun extremeFiniteVarianceDoesNotOverflowOrCollapse() {
        val large = HorizontalCovariance(Double.MAX_VALUE, Double.MAX_VALUE, 0.0).confidenceEllipse(.95)
        assertTrue(large.semiMajorM.isFinite() && large.semiMinorM.isFinite())
        val tiny = HorizontalCovariance(Double.MIN_VALUE, Double.MIN_VALUE, 0.0).confidenceEllipse(.95)
        assertTrue(tiny.semiMajorM > 0.0 && tiny.semiMinorM > 0.0)
    }

    @Test fun greaterConfidenceProducesLargerAxes() {
        val c = HorizontalCovariance(4.0, 2.0, 0.5)
        val low = c.confidenceEllipse(.6827)
        val high = c.confidenceEllipse(.95)
        assertTrue(high.semiMajorM > low.semiMajorM && high.semiMinorM > low.semiMinorM)
        assertEquals(.95, high.probability, 0.0)
    }
}
