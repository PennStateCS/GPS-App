package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.gltf.*
import org.junit.Assert.*
import org.junit.Test

class EllipsoidGeometryTest {
    @Test fun closedEllipsoidAndColorRoundTrip(){
        val m=EllipsoidGeometry.generate(MeshPoint(1.0,2.0,3.0),MeshPoint(2.0,1.0,3.0),
            doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0),32,16)
        assertTrue(MeshMeasurements.topology(m,0.0).closedOrientedEdges)
        assertTrue(MeshMeasurements.signedShellVolume(m)!!>0)
        val bytes=GlbMeshWriter.writeColored(m,1e-5,1000000,GlbColor(.1,.2,.3,.5))
        assertEquals(m.triangleCount,GlbMeshReader.read(bytes,10000,10000).triangleCount)
        assertTrue(runCatching{GlbColor(2.0,0.0,0.0,1.0)}.isFailure)
    }
}
