package consumer
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import io.github.pennstatecs.geokit.ar.calibration.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationConsumerTest {
    @Test fun publishedMathApis() {
        assertEquals(4.0,CartesianCovariance(1.0,4.0,9.0,0.0,0.0,0.0).ecefToEnu(0.0,0.0).xx,1e-12)
        assertEquals(2.0,WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0)),doubleArrayOf(2.0),doubleArrayOf(1.0)).parameters()[0],1e-12)
        val a=CalibrationPoint(0.0,0.0,0.0)
        val b=CalibrationPoint(1.0,2.0,3.0)
        assertEquals(1.0,ControlPointCalibration.fitTranslation(listOf(ControlPoint("a",a,b))).transform.translation.eastM,1e-12)
    }

    /** geokit-ar's calibration API hands consumers geokit-core types (api dependency) and its typed geometry failure. */
    @Test fun calibrationUncertaintyAndGeometryFailures() {
        val pts=listOf(
            ControlPoint("a",CalibrationPoint(0.0,0.0,0.0),CalibrationPoint(10.0,5.0,1.0)),
            ControlPoint("b",CalibrationPoint(20.0,0.0,0.0),CalibrationPoint(30.0,5.0,1.0)),
            ControlPoint("c",CalibrationPoint(0.0,20.0,0.0),CalibrationPoint(10.01,25.0,1.0)))
        val u=CalibrationDiagnostics.uncertainty(pts,heading=true,absoluteWeights=true)!!
        val c:CartesianCovariance=u.propagated(u.centroid)
        assertTrue(c.xx>0.0)
        assertEquals(16,u.centredParameterCovariance().size)
        val e=assertThrows(IllegalArgumentException::class.java){ControlPointCalibration.fitHeading(pts.take(1))}
        assertTrue(e is InsufficientControlGeometryException)
        assertEquals(3,RigidCalibration.fit(pts).fitResiduals.residuals.size)
    }
}
