package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class RigidCalibrationUncertaintyTest {
    private fun p(x:Double,y:Double,z:Double)=CalibrationPoint(x,y,z)
    private fun controls(offset:Double=0.0,weight:Double=100.0):List<ControlPoint> {
        val coordinates=listOf(p(10.0,0.0,0.0),p(-10.0,0.0,0.0),p(0.0,10.0,0.0),p(0.0,-10.0,0.0),p(0.0,0.0,10.0),p(0.0,0.0,-10.0))
        return coordinates.mapIndexed { i,q ->
            val a=p(q.eastM+offset,q.northM+offset,q.upM+offset)
            ControlPoint("$i",a,p(a.eastM+1,a.northM-2,a.upM+3),weight)
        }
    }

    @Test fun symmetricAnalyticCovariance() {
        val u=RigidCalibrationDiagnostics.uncertainty(controls(),true)!!
        val c=u.centredParameterCovariance()
        // Sum w=600; rotational information=4*100*10² for each axis.
        for(i in 0..5)for(j in 0..5)
            assertEquals(if(i!=j)0.0 else if(i<3)1.0/600 else 1.0/40000,c[6*i+j],1e-12)
        assertEquals(12,u.degreesOfFreedom)
        assertNull(u.geometry.weakestRotationAxis())
        assertEquals(sqrt(400.0/6),u.weakestRotationLeverArmM,1e-12)
        val predicted=u.propagated(p(20.0,0.0,0.0))
        assertEquals(1.0/600,predicted.xx,1e-12)
        assertEquals(1.0/600+.01,predicted.yy,1e-12)
        assertEquals(predicted.yy,predicted.zz,1e-12)
        val independent=CartesianCovariance(.1,.2,.3,0.0,0.0,0.0)
        assertEquals(predicted.xx+.1,u.propagatedWithIndependentPoint(p(20.0,0.0,0.0),independent).xx,1e-12)
        c[0]=99.0;assertEquals(1.0/600,u.centredParameterCovariance()[0],1e-12)
    }

    @Test fun largeOffsetAndOriginSign() {
        val u=RigidCalibrationDiagnostics.uncertainty(controls(6e6),true)!!
        val reference=RigidCalibrationDiagnostics.uncertainty(controls(),true)!!
        assertArrayEquals(reference.propagated(p(20.0,0.0,0.0)).matrix(),
            u.propagated(p(6e6+20,6e6,6e6)).matrix(),1e-12)
        val origin=u.parameterCovariance()
        // [Rc]× row 0 column 1 = -cZ, row 0 column 2 = cY.
        assertEquals(-6e6/40000,origin[4],1e-8)
        assertEquals(6e6/40000,origin[5],1e-8)
        assertEquals(origin[4],origin[24],0.0)
    }

    @Test fun planarGeometryAndRelativeScale() {
        val points=controls().take(4)
        val u=RigidCalibrationDiagnostics.uncertainty(points,true)!!
        assertArrayEquals(doubleArrayOf(sqrt(50.0),sqrt(50.0),10.0),u.geometry.principalLeverArmsM(),1e-12)
        assertNull(u.geometry.weakestRotationAxis())
        val noisy=points.mapIndexed{i,a->ControlPoint(a.id,a.source,p(a.target.eastM+.001*i,a.target.northM,a.target.upM),a.weight)}
        val a=RigidCalibrationDiagnostics.uncertainty(noisy,false)!!
        val b=RigidCalibrationDiagnostics.uncertainty(noisy.map{ControlPoint(it.id,it.source,it.target,it.weight*1e-8)},false)!!
        assertArrayEquals(a.centredParameterCovariance(),b.centredParameterCovariance(),1e-12)
        assertTrue(a.centredParameterCovariance()[0]>0)
    }

    @Test fun collinearRejected() {
        val points=(0..3).map { i -> val a=p(i.toDouble(),0.0,0.0);ControlPoint("$i",a,a) }
        assertTrue(runCatching { RigidCalibrationDiagnostics.uncertainty(points,true) }.exceptionOrNull() is InsufficientControlGeometryException)
    }
}
