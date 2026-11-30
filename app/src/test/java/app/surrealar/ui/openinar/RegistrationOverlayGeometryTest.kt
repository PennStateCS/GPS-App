package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.*
import org.junit.Test

class RegistrationOverlayGeometryTest {
    private val origin=LocalEnu(40.0,-76.0,300.0)
    private val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
    @Test fun mapsEnuIntoRotatedAnchorWorld() {
        val matrix=floatArrayOf(0f,0f,-1f,0f,0f,1f,0f,0f,1f,0f,0f,0f,10f,20f,30f,1f)
        assertArrayEquals(floatArrayOf(7f,24f,28f,1f),
            RegistrationOverlayGeometry.world(CalibrationPoint(2.0,3.0,4.0),matrix),0f)
    }
    @Test fun markerResidualsUseMetresAndUpdateWithPlacement() {
        val manager=ControlPointCorrespondenceManager("v1","site")
        for((i,role) in ControlPointCorrespondenceManager.Role.entries.withIndex()) {
            val local=MeshPoint(i.toDouble(),0.0,0.0)
            manager.add("p$i",MeshSnapping.Selection(local,MeshPoint(999.0,999.0,999.0),
                0,1.0,0.0,MeshSnapping.Snap.VERTEX),
                CalibrationPoint(i+0.2,0.0,0.0),"site",role)
        }
        fun resolve(m:FloatArray)=ModelCoordinateResolution("v1","site",m,origin,origin)
        val before=RegistrationOverlayGeometry.markers(manager,resolve(identity))
        assertEquals(2,before.size)
        assertTrue(before.all { it.problematic })
        assertEquals(.2,before.first().residualM,1e-9)
        assertEquals(ControlPointCorrespondenceManager.Role.CHECK,before.last().role)
        val moved=identity.copyOf().apply { this[12]=.2f }
        val after=RegistrationOverlayGeometry.markers(manager,resolve(moved))
        assertTrue(after.all { !it.problematic && it.residualM<1e-6 })
        assertTrue(RegistrationOverlayGeometry.markers(manager,resolve(identity),.3).none { it.problematic })
    }

    /** The per-frame overlay path uses the non-allocating form; it must agree exactly. */
    @Test fun worldIntoMatchesWorldAndReusesTheBuffer() {
        val anchor=floatArrayOf(0f,0f,-1f,0f, 0f,1f,0f,0f, 1f,0f,0f,0f, 5f,6f,7f,1f)
        val out=FloatArray(4)
        for(p in listOf(CalibrationPoint(0.0,0.0,0.0),CalibrationPoint(2.0,3.0,4.0),
            CalibrationPoint(-11.5,7.25,-0.5))) {
            val allocating=RegistrationOverlayGeometry.world(p,anchor)
            val reused=RegistrationOverlayGeometry.worldInto(p,anchor,out)
            assertSame(out,reused)
            for(i in 0..3) assertEquals(allocating[i],reused[i],0f)
        }
    }

    @Test fun worldIntoRejectsAnUndersizedBufferAndANonFiniteAnchor() {
        val anchor=floatArrayOf(1f,0f,0f,0f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
        assertTrue(runCatching {
            RegistrationOverlayGeometry.worldInto(CalibrationPoint(1.0,1.0,1.0),anchor,FloatArray(3))
        }.isFailure)
        val bad=anchor.copyOf().also { it[12]=Float.NaN }
        assertTrue(runCatching {
            RegistrationOverlayGeometry.worldInto(CalibrationPoint(1.0,1.0,1.0),bad,FloatArray(4))
        }.isFailure)
    }
}
