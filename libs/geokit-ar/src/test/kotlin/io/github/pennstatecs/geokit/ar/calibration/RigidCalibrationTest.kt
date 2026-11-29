package io.github.pennstatecs.geokit.ar.calibration
import org.junit.Assert.*
import org.junit.Test

class RigidCalibrationTest {
    private fun p(x:Double,y:Double,z:Double)=CalibrationPoint(x,y,z)
    @Test fun fullRotationAndTranslation() {
        val truth=RigidTransform3D(doubleArrayOf(0.0,0.0,1.0,1.0,0.0,0.0,0.0,1.0,0.0),p(4.0,5.0,6.0))
        val points=listOf(p(0.0,0.0,0.0),p(2.0,0.0,0.0),p(0.0,3.0,0.0),p(0.0,0.0,4.0)).mapIndexed{i,q->ControlPoint("$i",q,truth.apply(q),i+1.0)}
        val fit=RigidCalibration.fit(points)
        assertArrayEquals(truth.rotation(),fit.transform.rotation(),1e-10)
        assertEquals(0.0,fit.fitResiduals.spatialRmsM,1e-10)
        val q=p(7.0,8.0,9.0)
        assertEquals(q.upM,fit.transform.inverse(fit.transform.apply(q)).upM,1e-10)
    }
    @Test fun planarControlsSuffice() {
        val truth=RigidTransform3D(doubleArrayOf(1.0,0.0,0.0,0.0,0.0,-1.0,0.0,1.0,0.0),p(1.0,2.0,3.0))
        val points=listOf(p(0.0,0.0,0.0),p(3.0,0.0,0.0),p(0.0,4.0,0.0)).mapIndexed{i,q->ControlPoint("$i",q,truth.apply(q))}
        assertArrayEquals(truth.rotation(),RigidCalibration.fit(points).transform.rotation(),1e-10)
    }
    @Test fun rejectsCollinearAndReflectionMatrix() {
        val c=(0..3).map{val q=p(it.toDouble(),0.0,0.0);ControlPoint("$it",q,q)}
        assertTrue(runCatching{RigidCalibration.fit(c)}.isFailure)
        assertTrue(runCatching{RigidTransform3D(doubleArrayOf(-1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0),p(0.0,0.0,0.0))}.isFailure)
    }
}
