package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

class ExchangeVerificationTest {
    private fun iae(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull().let{it is IllegalArgumentException})

    @Test fun objRoundTripIsExactIncludingLargeCoordinates(){
        val r=Random(1)
        val v=DoubleArray(300){when(it%3){0->4.5e5+r.nextDouble();1->5.1e6+r.nextDouble();else->-0.0+r.nextGaussian()}}
        val m=TriangleMesh(v,IntArray(300){(it*7)%100})
        val w=StringWriter();ObjMesh.write(m,w)
        val back=ObjMesh.read(StringReader(w.toString()),100,100)
        assertArrayEquals(m.vertices(),back.vertices(),0.0);assertArrayEquals(m.indices(),back.indices())
        // CRLF, comments, groups and negative (relative) indices.
        val crlf=ObjMesh.read(StringReader("o a\r\nv 0 0 0 # c\r\nv 1 0 0\r\nv 0 1 0\r\ng g\r\ns off\r\nf -3 -2 -1\r\n"),10,10)
        assertArrayEquals(intArrayOf(0,1,2),crlf.indices())
    }

    @Test fun objUnsupportedRecordsAndBudgetsFailClosed(){
        for(t in listOf("v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1 2 3 1\n","v 0 0\n","v 0 0 0\nf 1 2 2\nf 1 2 4\n","vt 0 0\n","vn 0 0 1\n",
            "usemtl x\n","mtllib a.mtl\n","v 0 0 0\nv 1 0 0\nv 0 1 0\nf 1/1 2/2 3/3\n","v nan 0 0\n","v 1e309 0 0\n","f 1 2 3\n","v 0 0 0\nf 0 1 1\n"))
            iae{ObjMesh.read(StringReader(t),10,10)}
        iae{ObjMesh.read(StringReader("v 0 0 0\nv 0 0 0\n"),1,10)}
        iae{ObjMesh.read(StringReader("v 0 0 0\nf 1 1 1\nf 1 1 1\n"),10,1)}
        iae{ObjMesh.read(StringReader("v "+"1".repeat(70_000)),10,10)}
    }

    @Test fun binaryStlRoundTripAndValidation(){
        val box=MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,2.0,3.0)))
        val bytes=BinaryStlMesh.write(box,0.0,10_000)
        assertEquals(84+50*12,bytes.size)
        val back=BinaryStlMesh.read(bytes,12)
        assertEquals(36,back.vertexCount);assertEquals(12,back.triangleCount)
        for(i in 0 until 12){val a=box.triangle(i);val b=back.triangle(i)
            assertEquals(a.a,b.a);assertEquals(a.b,b.b);assertEquals(a.c,b.c)
            // Stored facet normals are the rounded triangle normals.
            val n=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).let{bb->MeshPoint(bb.getFloat(84+50*i).toDouble(),bb.getFloat(88+50*i).toDouble(),bb.getFloat(92+50*i).toDouble())}
            assertEquals(0.0,(n-a.normal()!!).norm(),1e-7)}
        assertEquals(MeshMeasurements.surfaceArea(box),MeshMeasurements.surfaceArea(back),1e-12)
        iae{BinaryStlMesh.read(bytes,11)}
        iae{BinaryStlMesh.read(bytes.copyOf(bytes.size-1),12)}
        iae{BinaryStlMesh.read(bytes+ByteArray(50),12)}
        val attr=bytes.copyOf();attr[84+48]=1;iae{BinaryStlMesh.read(attr,12)}
        val nan=bytes.copyOf();ByteBuffer.wrap(nan).order(ByteOrder.LITTLE_ENDIAN).putFloat(84+12,Float.NaN);iae{BinaryStlMesh.read(nan,12)}
        val huge=bytes.copyOf();ByteBuffer.wrap(huge).order(ByteOrder.LITTLE_ENDIAN).putInt(80,-1);iae{BinaryStlMesh.read(huge,1000)}
        // Precision budget at large offsets.
        val far=MeshGeneration.box(MeshBox(MeshPoint(5e6+0.3,5e6,0.0),MeshPoint(5e6+1.3,5e6+1.0,1.0)))
        iae{BinaryStlMesh.write(far,1e-3,10_000)}
        iae{BinaryStlMesh.write(box,0.0,100)}
        assertEquals(84,BinaryStlMesh.write(TriangleMesh(doubleArrayOf(),intArrayOf()),0.0,84).size)
    }
}
