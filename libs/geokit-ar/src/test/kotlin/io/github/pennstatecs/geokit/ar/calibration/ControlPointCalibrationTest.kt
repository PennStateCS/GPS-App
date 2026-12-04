package io.github.pennstatecs.geokit.ar.calibration
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class ControlPointCalibrationTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    @Test fun translationAndHeading() {
        val truth=HeadingTransform(35.0,p(4.0,-7.0,2.0))
        val controls=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,20.0,3.0)).mapIndexed { i,q -> ControlPoint("$i",q,truth.apply(q),i+1.0) }
        val fit=ControlPointCalibration.fitHeading(controls)
        assertEquals(35.0,fit.transform.headingDeg,1e-10)
        assertEquals(0.0,fit.fitResiduals.spatialRmsM,1e-10)
        val check=p(8.0,9.0,4.0)
        val report=ControlPointCalibration.evaluate(fit.transform,listOf(ControlPoint("check",check,truth.apply(check))))
        assertEquals(0.0,report.spatialRmsM,1e-10)
        assertEquals(check.eastM,fit.transform.inverse(truth.apply(check)).eastM,1e-10)
    }
    @Test fun northRotatesEast() {
        val v=HeadingTransform(90.0,p(0.0,0.0)).apply(p(0.0,1.0))
        assertEquals(1.0,v.eastM,1e-12)
        assertEquals(0.0,v.northM,1e-12)
    }
    @Test fun weightedTranslationAndResiduals() {
        val fit=ControlPointCalibration.fitTranslation(listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0),3.0),ControlPoint("b",p(0.0,0.0),p(10.0,0.0))))
        assertEquals(2.5,fit.transform.translation.eastM,1e-12)
        assertEquals(-2.5,fit.fitResiduals.residuals[0].delta.eastM,1e-12)
        assertEquals(sqrt(18.75),fit.fitResiduals.horizontalRmsM,1e-12)
    }
    @Test fun degenerateGeometryRejected() {
        assertTrue(runCatching { ControlPointCalibration.fitHeading(listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0)))) }.isFailure)
        assertTrue(runCatching { ControlPointCalibration.fitHeading(listOf(ControlPoint("a",p(0.0,0.0),p(0.0,0.0)),ControlPoint("b",p(0.0,0.0),p(1.0,1.0)))) }.isFailure)
    }

    @Test fun verticalFitEstimatesOnlyTheWeightedHeightOffset() {
        val points = listOf(
            ControlPoint("a", CalibrationPoint(0.0, 0.0, 10.0), CalibrationPoint(3.0, -1.0, 10.52), 1.0),
            ControlPoint("b", CalibrationPoint(20.0, 0.0, 11.0), CalibrationPoint(23.2, -0.8, 11.47), 2.0),
            ControlPoint("c", CalibrationPoint(0.0, 20.0, 9.0), CalibrationPoint(2.9, 19.1, 9.55), 4.0))
        val v = ControlPointCalibration.fitVertical(points)
        val t = v.fit.transform
        assertEquals(0.0, t.headingDeg, 0.0)
        assertEquals(0.0, t.translation.eastM, 0.0); assertEquals(0.0, t.translation.northM, 0.0)
        // Weighted mean of the height differences 0.52, 0.47, 0.55 with weights 1, 2, 4.
        val du = (0.52 * 1 + 0.47 * 2 + 0.55 * 4) / 7
        assertEquals(du, t.translation.upM, 1e-12)
        // Residuals are full 3D (horizontal offsets are not absorbed).
        assertEquals(3.0, v.fit.fitResiduals.residuals[0].delta.eastM, 1e-12)
        val r = listOf(0.52, 0.47, 0.55).map { it - du }
        val w = listOf(1.0, 2.0, 4.0)
        val expected = sqrt(w.indices.sumOf { w[it] * r[it] * r[it] } / ((3 - 1) * w.sum()))
        assertEquals(expected, v.conditionalUpSigmaM!!, 1e-12)
        // Scaling every weight leaves the offset and sigma unchanged.
        val scaled = ControlPointCalibration.fitVertical(points.map { ControlPoint(it.id, it.source, it.target, it.weight * 1e-6) })
        assertEquals(du, scaled.fit.transform.translation.upM, 1e-12)
        assertEquals(expected, scaled.conditionalUpSigmaM!!, 1e-12)
        assertNull(ControlPointCalibration.fitVertical(points.take(1)).conditionalUpSigmaM)
    }
}
