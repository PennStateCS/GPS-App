package io.github.pennstatecs.geokit.models.gltf

import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlbMeshReaderTest {
    private fun fixture(index:Int=2,mode:Int=4):ByteArray {
        val json="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":40}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":3}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5121,"count":3,"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1,"mode":$mode}]}],"nodes":[{"translation":[100,200,300],"children":[1]},{"mesh":0,"scale":[-2,3,1]}],"scenes":[{"nodes":[0]}],"scene":0}"""
        val j=json.padEnd((json.length+3)/4*4,' ').toByteArray(Charsets.UTF_8)
        val bin=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN)
        for(x in floatArrayOf(0f,0f,0f,1f,0f,0f,0f,1f,0f))bin.putFloat(x)
        bin.put(0.toByte()).put(1.toByte()).put(index.toByte())
        val out=ByteBuffer.allocate(28+j.size+40).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity()).putInt(j.size).putInt(0x4E4F534A).put(j)
        out.putInt(40).putInt(0x004E4942).put(bin.array())
        return out.array()
    }
    @Test fun transformsAndReflectedWinding(){
        val m=GlbMeshReader.read(fixture(),10,10)
        assertEquals(3,m.vertexCount);assertEquals(1,m.triangleCount)
        assertEquals(MeshPoint(98.0,200.0,300.0),m.vertex(1))
        assertEquals(MeshPoint(100.0,203.0,300.0),m.vertex(2))
        assertArrayEquals(intArrayOf(0,2,1),m.indices())
        assertEquals(3.0,m.triangle(0).area(),1e-14)
    }
    @Test fun rejectsInvalidIndexModeAndBudget(){
        assertTrue(runCatching{GlbMeshReader.read(fixture(3),10,10)}.isFailure)
        assertTrue(runCatching{GlbMeshReader.read(fixture(mode=1),10,10)}.isFailure)
        assertTrue(runCatching{GlbMeshReader.read(fixture(),2,10)}.isFailure)
    }
}
