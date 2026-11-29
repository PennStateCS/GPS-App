package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Test

class MeshExchangeTest {
    @Test fun objRoundTripAndNegativeIndices(){
        val mesh=ObjMesh.read(StringReader("v 0 0 0\nv 1 0 0\nv 0 1 0\nf -3 -2 -1\n"),3,1)
        val out=StringWriter();ObjMesh.write(mesh,out)
        val copy=ObjMesh.read(StringReader(out.toString()),3,1)
        assertArrayEquals(mesh.vertices(),copy.vertices(),0.0)
        assertArrayEquals(mesh.indices(),copy.indices())
        assertTrue(runCatching{ObjMesh.read(StringReader("v 0 0 0\nf 1 2 3"),3,1)}.isFailure)
        assertTrue(runCatching{ObjMesh.read(StringReader("mtllib external.mtl"),3,1)}.isFailure)
    }
    @Test fun binaryStlRoundTrip(){
        val mesh=MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(2.0,3.0,4.0)))
        val bytes=BinaryStlMesh.write(mesh,0.0,10000)
        val copy=BinaryStlMesh.read(bytes,12)
        assertEquals(36,copy.vertexCount)
        assertEquals(52.0,MeshMeasurements.surfaceArea(copy),1e-12)
        assertTrue(runCatching{BinaryStlMesh.read(bytes,11)}.isFailure)
        assertTrue(runCatching{BinaryStlMesh.read(bytes.copyOf(bytes.size-1),12)}.isFailure)
    }
    @Test fun stlRejectsPrecisionLoss(){
        val mesh=TriangleMesh(doubleArrayOf(6000000.0,0.0,0.0,6000000.1,0.0,0.0,6000000.0,1.0,0.0),intArrayOf(0,1,2))
        assertTrue(runCatching{BinaryStlMesh.write(mesh,.01,10000)}.isFailure)
        assertTrue(runCatching{BinaryStlMesh.write(mesh,1.0,10000)}.isFailure)
    }
}
