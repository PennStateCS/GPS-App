package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class ResidualComparisonTest {
    private val zero=CalibrationPoint(0.0,0.0,0.0)
    private val identity=HeadingTransform(0.0,zero)
    private fun report(vararg points: ControlPoint)=ControlPointCalibration.evaluate(identity,points.toList())

    @Test fun signedVectorsAndOrderMatterCorrectly() {
        val p=ControlPoint("a",zero,CalibrationPoint(3.0,4.0,0.0))
        val q=ControlPoint("b",zero,zero)
        val reversed=ControlPoint("a",zero,CalibrationPoint(-3.0,-4.0,0.0))
        val result=ResidualComparison.compare(report(p,q),report(q,reversed))
        assertEquals(10.0,result.maximumDifferenceM,0.0)
        assertEquals(2,result.count)
        assertEquals(0.0,ResidualComparison.compare(report(p,q),report(q,p)).maximumDifferenceM,0.0)
    }

    @Test fun rejectsChangedIds() {
        assertTrue(runCatching {
            ResidualComparison.compare(report(ControlPoint("a",zero,zero)),
                report(ControlPoint("b",zero,zero)))
        }.isFailure)
    }
}
