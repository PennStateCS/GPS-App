package io.github.pennstatecs.geokit.ar.calibration
import io.github.pennstatecs.geokit.local.LocalEnu
import kotlin.test.*
class RegistrationNetworkGeometryTest {
    @Test fun residualDirectionAndCoverage(){
        val origin=LocalEnu(41.0,-76.0,200.0)
        fun p(e:Double,n:Double)=CalibrationPoint(e,n,0.0)
        fun fit(id:String,e:Double,n:Double)=RegistrationNetworkGeometry.Control(id,RegistrationNetworkGeometry.Role.FIT,p(e,n),null)
        val check=RegistrationNetworkGeometry.Control("check",RegistrationNetworkGeometry.Role.CHECK,p(20.0,20.0),CalibrationPoint(1.0,2.0,3.0))
        val n=RegistrationNetworkGeometry.build(origin,listOf(fit("a",0.0,0.0),fit("b",10.0,0.0),fit("c",0.0,10.0),check))
        assertEquals(3,n.hull.size);assertEquals(setOf("check"),n.outsideChecks)
        val predicted=n.points.last().predicted!!
        val enu=origin.toEnu(predicted.latDeg,predicted.lonDeg,predicted.heightM)
        assertEquals(19.0,enu[0],1e-6);assertEquals(18.0,enu[1],1e-6);assertEquals(-3.0,enu[2],1e-6)
    }
}
