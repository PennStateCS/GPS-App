package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class ReprojectionDirectionTest {
    private fun fixture():ByteArray {
        val bin=ByteBuffer.allocate(3*48).order(ByteOrder.LITTLE_ENDIAN)
        for(i in 0..2){
            bin.putFloat(-76f+i*.0001f).putFloat(300f).putFloat(-41f-i*.0001f)
            bin.putFloat(0f).putFloat(1f).putFloat(0f)
            bin.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(1f)
            bin.putFloat(.25f).putFloat(.75f)
        }
        val json="""{"asset":{"version":"2.0"},"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
        "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TANGENT":2,"TEXCOORD_0":3}}]}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-76,300,-41.0002],"max":[-75.9998,300,-41]},
        {"bufferView":0,"byteOffset":12,"componentType":5126,"count":3,"type":"VEC3"},
        {"bufferView":0,"byteOffset":24,"componentType":5126,"count":3,"type":"VEC4"},
        {"bufferView":0,"byteOffset":40,"componentType":5126,"count":3,"type":"VEC2"}],
        "bufferViews":[{"buffer":0,"byteLength":144,"byteStride":48}],"buffers":[{"byteLength":144}]}"""
        return GlbTestFixtures.glbWithJsonAndBin(json,bin.array())
    }
    private fun edit(bytes:ByteArray,change:(JSONObject)->Unit):ByteArray {
        val glb=GlbContainer.parse(bytes)!!;val j=JSONObject(glb.text(glb.json!!));change(j)
        return glb.rewriteJson(j.toString().toByteArray(Charsets.UTF_8))
    }
    @Test fun directionsAgainstFiniteDifferenceAndUvsPreserved(){
        val input=fixture();val saved=input.copyOf()
        val r=GlbGeoreferenceReprojector.reproject(input) as GlbGeoreferenceReprojector.Result.Reprojected
        assertArrayEquals(saved,input)
        val src=ByteBuffer.wrap(GlbTestFixtures.parse(input).bin!!).order(ByteOrder.LITTLE_ENDIAN)
        val dst=ByteBuffer.wrap(GlbTestFixtures.parse(r.bytes).bin!!).order(ByteOrder.LITTLE_ENDIAN)
        val enu=LocalEnu(r.origin.latitudeDeg,r.origin.longitudeDeg,r.origin.heightM)
        fun map(lon:Double,h:Double,z:Double):MeshPoint{
            val v=enu.toEnu(-z,lon,h);return MeshPoint(-v[0],v[2],v[1])
        }
        for(i in 0..2){
            val o=i*48;val x=src.getFloat(o).toDouble();val y=src.getFloat(o+4).toDouble();val z=src.getFloat(o+8).toDouble()
            val east=(map(x+1e-5,y,z)-map(x-1e-5,y,z)).unit()
            val north=(map(x,y,z+1e-5)-map(x,y,z-1e-5)).unit()
            val expected=north.cross(east).unit()
            fun vector(at:Int)=MeshPoint(dst.getFloat(at).toDouble(),dst.getFloat(at+4).toDouble(),dst.getFloat(at+8).toDouble())
            val n=vector(o+12);val t=vector(o+24)
            assertEquals(1.0,n.dot(expected),1e-6);assertEquals(1.0,t.dot(east),1e-6)
            assertEquals(0.0,n.dot(t),1e-6);assertEquals(1f,dst.getFloat(o+36),0f)
            assertEquals(src.getInt(o+40),dst.getInt(o+40));assertEquals(src.getInt(o+44),dst.getInt(o+44))
        }
    }
    @Test fun rejectTranslatedNodeAndAliasedUv(){
        val a=edit(fixture()){it.getJSONArray("nodes").getJSONObject(0).put("translation",org.json.JSONArray("[1,0,0]"))}
        val b=edit(fixture()){it.getJSONArray("accessors").getJSONObject(3).put("byteOffset",4)}
        for(bytes in listOf(a,b)){
            val saved=bytes.copyOf()
            val r=GlbGeoreferenceReprojector.reproject(bytes) as GlbGeoreferenceReprojector.Result.Rejected
            assertEquals(GlbGeoreferenceReprojector.Result.Rejected.Reason.UNSUPPORTED_LAYOUT,r.reason)
            assertArrayEquals(saved,bytes)
        }
    }
    @Test fun rejectInvalidTangent(){
        val bytes=fixture();val glb=GlbContainer.parse(bytes)!!
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putFloat(glb.bin!!.contentStart+36,0f)
        val r=GlbGeoreferenceReprojector.reproject(bytes) as GlbGeoreferenceReprojector.Result.Rejected
        assertEquals(GlbGeoreferenceReprojector.Result.Rejected.Reason.INVALID_DIRECTION,r.reason)
    }

    @Test fun rejectCyclesAndInvalidSceneRoots(){
        val a=edit(fixture()){it.getJSONArray("nodes").getJSONObject(0).put("children",org.json.JSONArray("[0]"))}
        val b=edit(fixture()){it.getJSONArray("scenes").getJSONObject(0).put("nodes",org.json.JSONArray("[1]"))}
        for(bytes in listOf(a,b)){
            val saved=bytes.copyOf()
            val r=GlbGeoreferenceReprojector.reproject(bytes) as GlbGeoreferenceReprojector.Result.Rejected
            assertEquals(GlbGeoreferenceReprojector.Result.Rejected.Reason.UNSUPPORTED_LAYOUT,r.reason)
            assertArrayEquals(saved,bytes)
        }
    }
    @Test fun rejectActualVertexOutsideDeclaredLocalDomain(){
        val bytes=fixture();val glb=GlbContainer.parse(bytes)!!
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putFloat(glb.bin!!.contentStart,-70f)
        val r=GlbGeoreferenceReprojector.reproject(bytes) as GlbGeoreferenceReprojector.Result.Rejected
        assertEquals(GlbGeoreferenceReprojector.Result.Rejected.Reason.INVALID_POSITION,r.reason)
    }
}
