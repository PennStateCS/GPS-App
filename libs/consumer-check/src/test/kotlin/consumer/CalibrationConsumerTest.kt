package consumer
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import io.github.pennstatecs.geokit.ar.calibration.*
import org.junit.Assert.assertEquals
import org.junit.Test

class CalibrationConsumerTest {
    @Test fun publishedMathApis() {
        assertEquals(4.0,CartesianCovariance(1.0,4.0,9.0,0.0,0.0,0.0).ecefToEnu(0.0,0.0).xx,1e-12)
        assertEquals(2.0,WeightedLeastSquares.solve(arrayOf(doubleArrayOf(1.0)),doubleArrayOf(2.0),doubleArrayOf(1.0)).parameters()[0],1e-12)
        val a=CalibrationPoint(0.0,0.0,0.0)
        val b=CalibrationPoint(1.0,2.0,3.0)
        assertEquals(1.0,ControlPointCalibration.fitTranslation(listOf(ControlPoint("a",a,b))).transform.translation.eastM,1e-12)
    }
}
