package io.github.pennstatecs.geokit.models.gltf

import io.github.pennstatecs.geokit.models.generate.EllipsoidGeometry
import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.optimize.MeshDiagnostics
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GlbMeshReader against fixtures from tools/geometry/gen_glb_fixtures.py (numpy/scipy reference),
 * and GlbMeshWriter round trips. Writer outputs can be exported for the Khronos validator with
 * GEOKIT_EXPORT_GLB_DIR=<dir>. */
class GlbMeshVerificationTest {
    private fun resource(name:String):ByteArray=
        requireNotNull(javaClass.getResourceAsStream("/geometry/$name")){"missing fixture $name"}.use{it.readBytes()}

    private fun canonical(t:DoubleArray):List<Double>{
        // Rotate so the lexicographically smallest vertex is first; winding preserved.
        val vs=listOf(t.copyOfRange(0,3).toList(),t.copyOfRange(3,6).toList(),t.copyOfRange(6,9).toList())
        // Coordinates are rounded to 1e-6 for ordering only, so tiny float differences do not reorder.
        fun key(v:List<Double>)=v.map{Math.round(it*1e6)}
        val k=vs.indices.minWithOrNull{a,b->val x=key(vs[a]);val y=key(vs[b])
            if(x[0]!=y[0])x[0].compareTo(y[0]) else if(x[1]!=y[1])x[1].compareTo(y[1]) else x[2].compareTo(y[2])}!!
        return (0..2).flatMap{vs[(k+it)%3]}
    }

    @Test fun richSceneMatchesIndependentFlattening(){
        val m=GlbMeshReader.read(resource("rich-scene.glb"),1000,1000)
        val expected=JSONObject(String(resource("expected.json"),Charsets.UTF_8)).getJSONObject("richScene").getJSONArray("triangles")
        assertEquals(expected.length(),m.triangleCount)
        val want=(0 until expected.length()).map{i->val a=expected.getJSONArray(i);canonical(DoubleArray(9){a.getString(it).toDouble()})}
            .sortedWith{a,b->a.zip(b).map{(x,y)->Math.round(x*1e6).compareTo(Math.round(y*1e6))}.firstOrNull{it!=0}?:0}
        val got=(0 until m.triangleCount).map{i->val t=m.triangle(i)
            canonical(doubleArrayOf(t.a.x,t.a.y,t.a.z,t.b.x,t.b.y,t.b.z,t.c.x,t.c.y,t.c.z))}
            .sortedWith{a,b->a.zip(b).map{(x,y)->Math.round(x*1e6).compareTo(Math.round(y*1e6))}.firstOrNull{it!=0}?:0}
        var maxErr=0.0
        for((w,g) in want.zip(got))for(k in 0..8){maxErr=maxOf(maxErr,Math.abs(w[k]-g[k]))}
        println("VERIFY rich-scene GLB triangles=${m.triangleCount} maxAbsErr=$maxErr")
        assertTrue("max abs error $maxErr",maxErr<=1e-9)
        // Reflected node: its triangles' normals are reversed relative to the un-mirrored instance,
        // so the reader keeps outward/front faces consistent (determinant < 0 swaps winding).
        assertEquals(10,m.triangleCount)
        // Scene 1 is the default; the node only in scene 0 (x = -500) is not extracted.
        assertTrue(m.bounds()!!.min.x>-100)
    }

    @Test fun rejectedFixturesFailWithIllegalArgumentException(){
        val names=JSONObject(String(resource("expected.json"),Charsets.UTF_8)).getJSONArray("invalid")
        assertEquals(25,names.length())
        for(i in 0 until names.length()){
            val n=names.getString(i)
            val e=runCatching{GlbMeshReader.read(resource(n),1000,1000)}.exceptionOrNull()
            assertTrue("$n -> $e",e is IllegalArgumentException)
        }
        assertEquals(1,GlbMeshReader.read(resource("valid-base.glb"),10,10).triangleCount)
    }

    private fun glb(json:String,bin:ByteArray=ByteArray(4)):ByteArray{
        val j=json.padEnd((json.length+3)/4*4,' ').toByteArray(Charsets.UTF_8)
        val b=bin.copyOf((bin.size+3)/4*4)
        val out=ByteBuffer.allocate(28+j.size+b.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity()).putInt(j.size).putInt(0x4E4F534A).put(j).putInt(b.size).putInt(0x004E4942).put(b)
        return out.array()
    }

    /** Regression: a deeply nested JSON chunk threw StackOverflowError (an Error, which also escaped
     * GeometryInspector's catch); malformed/incomplete JSON leaked checked org.json.JSONException. */
    @Test fun malformedAndDeeplyNestedJsonAreIllegalArgument(){
        val deep="{\"asset\":{\"version\":\"2.0\"},\"extras\":"+"[".repeat(200_000)+"]".repeat(200_000)+"}"
        assertTrue(runCatching{GlbMeshReader.read(glb(deep),10,10)}.exceptionOrNull() is IllegalArgumentException)
        val okDepth="{\"asset\":{\"version\":\"2.0\"},\"extras\":"+"[".repeat(100)+"]".repeat(100)+",\"x\":\"[[[[{{{{\\\"\"}"
        val e=runCatching{GlbMeshReader.read(glb(okDepth),10,10)}.exceptionOrNull()
        assertTrue("$e",e is IllegalArgumentException&&e.message!!.contains("glTF JSON")) // fails later: no buffers
        for(bad in listOf("{\"asset\":{\"version\":\"2.0\"}","{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"byteLength\":4}]}",
            "[1,2,3]","{\"asset\":{\"version\":2.0}}","{}"))
            assertTrue(bad,runCatching{GlbMeshReader.read(glb(bad),10,10)}.exceptionOrNull() is IllegalArgumentException)
        val f=File.createTempFile("deep",".glb");f.deleteOnExit();f.writeBytes(glb(deep))
        assertNull(GeometryInspector.inspect(f,10_000_000,10,10,0.0))
    }

    @Test fun writerRoundTripAndPrecisionBudget(){
        val meshes=mapOf(
            "box" to MeshGeneration.box(MeshBox(MeshPoint(-1.0,-2.0,-3.0),MeshPoint(4.0,5.0,6.0))),
            "cylinder" to MeshGeneration.cylinder(MeshPoint(0.0,0.0,0.0),MeshPoint(3.0,1.0,2.0),0.5,24,true),
            "ellipsoid" to EllipsoidGeometry.generate(MeshPoint(1.0,1.0,1.0),MeshPoint(3.0,2.0,1.0),
                doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0),32,16))
        val export=System.getenv("GEOKIT_EXPORT_GLB_DIR")?.let{File(it).apply{mkdirs()}}
        for((name,m) in meshes){
            for(color in listOf(null,GlbColor(0.2,0.4,0.6,0.5))){
                val bytes=GlbMeshWriter.writeColored(m,1e-6,10_000_000,color)
                export?.let{File(it,"geokit-$name-${if(color==null)"plain" else "color"}.glb").writeBytes(bytes)}
                val back=GlbMeshReader.read(bytes,100_000,100_000)
                assertArrayEquals(m.indices(),back.indices())
                for(i in 0 until m.vertexCount)assertEquals(0.0,(m.vertex(i)-back.vertex(i)).norm(),1e-6)
                val json=JSONObject(GlbContainerJson.of(bytes))
                assertEquals(if(color==null)0 else 1,json.optJSONArray("materials")?.length()?:0)
                // Accessor min/max equal the actual float32 positions (validator requirement).
                val acc=json.getJSONArray("accessors").getJSONObject(0)
                val b=back.bounds()!!
                assertEquals(b.min.x,acc.getJSONArray("min").getDouble(0),0.0);assertEquals(b.max.z,acc.getJSONArray("max").getDouble(2),0.0)
            }
        }
        // Large absolute coordinates exceed the float32 budget unless rebased first.
        val far=MeshGeneration.box(MeshBox(MeshPoint(4.5e5+0.123,5.1e6+0.456,0.0),MeshPoint(4.5e5+1.123,5.1e6+1.456,1.0)))
        assertTrue(runCatching{GlbMeshWriter.write(far,1e-3,10_000_000)}.exceptionOrNull() is IllegalArgumentException)
        val p=MeshDiagnostics.floatPrecision(far,1e-3)
        assertTrue(p.verticesOverTolerance>0&&p.maximumError!!>1e-3)
        val rebased=MeshFrames.rebase(MeshPoint(4.5e5,5.1e6,0.0)).transform(far)
        assertEquals(8,GlbMeshReader.read(GlbMeshWriter.write(rebased,1e-6,10_000_000),10,20).vertexCount)
        if(export!=null)File(export,"geokit-rebased-box.glb").writeBytes(GlbMeshWriter.write(rebased,1e-6,10_000_000))
        assertTrue(runCatching{GlbMeshWriter.write(TriangleMesh(doubleArrayOf(),intArrayOf()),1.0,1000)}.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching{GlbMeshWriter.write(rebased,1e-6,100)}.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun inspectorReportsFixtureFacts(){
        val f=File.createTempFile("rich",".glb");f.deleteOnExit();f.writeBytes(resource("rich-scene.glb"))
        val i=GeometryInspector.inspect(f,1_000_000,1000,1000,1e-3)!!
        assertEquals(10L*12,i.memory.indexBytes)
        assertFalse(i.topology.closedOrientedEdges)
        val bad=File.createTempFile("bad",".glb");bad.deleteOnExit();bad.writeBytes(resource("invalid-sparse-accessor.glb"))
        assertNull(GeometryInspector.inspect(bad,1_000_000,1000,1000,1e-3))
        val txt=File.createTempFile("plain",".gltf");txt.deleteOnExit();txt.writeText("{}")
        assertNull(GeometryInspector.inspect(txt,1000,10,10,0.0))
    }
}

/** Test helper: JSON chunk text of a GLB. */
internal object GlbContainerJson {
    fun of(bytes:ByteArray):String{
        val c=requireNotNull(io.github.pennstatecs.geokit.models.glb.GlbContainer.parse(bytes))
        return c.text(c.json!!)
    }
}
