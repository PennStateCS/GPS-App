package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random

/**
 * Bounded deterministic fuzzing. Every case must either return a mesh within the explicit budgets
 * or throw IllegalArgumentException; any other Throwable (including Errors) fails with its seed.
 * Seeds: GLB 0x6E0B_0001, OBJ 0x6E0B_0002, STL 0x6E0B_0003, constructor 0x6E0B_0004.
 * Counts are the CASES_* constants (16 000 GLB, 4 000 OBJ, 4 000 STL, 4 000 constructor).
 */
class GeometryFuzzTest {
    companion object {
        const val CASES_GLB_BYTES=6000;const val CASES_GLB_TRUNCATE=1000;const val CASES_GLB_CHUNK=1000
        const val CASES_GLB_JSON=8000;const val CASES_OBJ=4000;const val CASES_STL=4000;const val CASES_CTOR=4000
        const val MAX_VERTICES=20_000;const val MAX_TRIANGLES=20_000
    }
    private var slowestNanos=0L

    private fun <T> accept(label:String,block:()->T):T?{
        val start=System.nanoTime()
        val r=try{block()}catch(e:IllegalArgumentException){null}catch(t:Throwable){
            throw AssertionError("$label: unexpected ${t.javaClass.name}: ${t.message}",t)}
        slowestNanos=maxOf(slowestNanos,System.nanoTime()-start)
        return r
    }
    private fun check(m:TriangleMesh?){
        if(m==null)return
        assertTrue(m.vertexCount<=MAX_VERTICES&&m.triangleCount<=MAX_TRIANGLES)
        for(i in m.indices())assertTrue(i in 0 until m.vertexCount)
        for(v in m.vertices())assertTrue(v.isFinite())
    }
    private fun resource(name:String)=requireNotNull(javaClass.getResourceAsStream("/geometry/$name")).use{it.readBytes()}

    private fun corpus():List<ByteArray> = listOf(resource("rich-scene.glb"),resource("valid-base.glb"),
        GlbMeshWriter.write(MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,2.0,3.0))),1e-6,1_000_000),
        GlbMeshWriter.write(MeshGeneration.cylinder(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,5.0),1.0,16,true),1e-6,1_000_000))

    private fun splitGlb(b:ByteArray):Pair<String,ByteArray>{
        val bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val jl=bb.getInt(12);val json=String(b,20,jl,Charsets.UTF_8)
        val bin=if(b.size>20+jl+8)b.copyOfRange(28+jl,b.size) else ByteArray(0)
        return json to bin
    }
    private fun joinGlb(json:String,bin:ByteArray):ByteArray{
        val j=json.toByteArray(Charsets.UTF_8).let{it+ByteArray((4-it.size%4)%4){32}}
        val out=ByteBuffer.allocate(28+j.size+bin.size).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(out.capacity()).putInt(j.size).putInt(0x4E4F534A).put(j).putInt(bin.size).putInt(0x004E4942).put(bin)
        return out.array()
    }

    @Test(timeout=600_000) fun glbReaderNeverCrashesOrOverAllocates(){
        val r=Random(0x6E0B_0001);val base=corpus();var ok=0
        repeat(CASES_GLB_BYTES){c->
            val b=base[c%base.size].copyOf();repeat(1+r.nextInt(8)){b[r.nextInt(b.size)]=r.nextInt(256).toByte()}
            val mesh=accept("glb bytes $c"){GlbMeshReader.read(b,MAX_VERTICES,MAX_TRIANGLES)}
            check(mesh);if(mesh!=null)ok++
        }
        repeat(CASES_GLB_TRUNCATE){c->
            val src=base[c%base.size];val b=src.copyOf(r.nextInt(src.size))
            assertNull(accept("glb truncate $c"){GlbMeshReader.read(b,MAX_VERTICES,MAX_TRIANGLES)})
        }
        val lengths=intArrayOf(0,-1,Int.MIN_VALUE,Int.MAX_VALUE,1,3,4,7,0x7FFFFFF8)
        repeat(CASES_GLB_CHUNK){c->
            val b=base[c%base.size].copyOf();val bb=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            val at=listOf(8,12,8+12+bb.getInt(12)+8-8)[r.nextInt(3)]
            bb.putInt(at,if(r.nextBoolean())lengths[r.nextInt(lengths.size)] else r.nextInt())
            check(accept("glb chunk $c"){GlbMeshReader.read(b,MAX_VERTICES,MAX_TRIANGLES)})
        }
        val replacements=listOf("-1","0","1","3","2147483647","4294967295","9007199254740993","1e308","-0","0.5","\"0\"","null","true","[]","{}","252","256","5120","5126","5125")
        val number=Regex("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?")
        var accepted=0
        repeat(CASES_GLB_JSON){c->
            val (json,bin)=splitGlb(base[c%base.size])
            val matches=number.findAll(json).toList()
            var text=json
            repeat(1+r.nextInt(3)){
                val ms=number.findAll(text).toList();if(ms.isEmpty())return@repeat
                val m=ms[r.nextInt(ms.size)]
                text=text.substring(0,m.range.first)+replacements[r.nextInt(replacements.size)]+text.substring(m.range.last+1)
            }
            if(matches.isEmpty())return@repeat
            val mesh=accept("glb json $c"){GlbMeshReader.read(joinGlb(text.trimEnd(),bin),MAX_VERTICES,MAX_TRIANGLES)}
            check(mesh);if(mesh!=null)accepted++
        }
        println("VERIFY fuzz GLB cases=${CASES_GLB_BYTES+CASES_GLB_TRUNCATE+CASES_GLB_CHUNK+CASES_GLB_JSON} byteFlipAccepted=$ok jsonAccepted=$accepted slowestMs=${slowestNanos/1e6}")
    }

    @Test(timeout=300_000) fun objReaderNeverCrashes(){
        val r=Random(0x6E0B_0002)
        val base="# t\no box\nv 0 0 0\nv 1 0 0\nv 1 1 0\nv 0 1 0\nf 1 2 3\nf -4 -2 -1\n"
        val garbage=listOf("nan","inf","-0","1e309","99999999999999999999","0","-5","1/2/3","","x","f","v","vt 0 0","usemtl a","\u0000","1.5","0x10","1d")
        var accepted=0
        repeat(CASES_OBJ){c->
            val tokens=base.split(" ","\n").toMutableList()
            repeat(1+r.nextInt(4)){tokens[r.nextInt(tokens.size)]=garbage[r.nextInt(garbage.size)]}
            val text=tokens.joinToString(if(r.nextInt(4)==0)"\n" else " ").let{if(c%500==0)it+"v "+"1".repeat(70_000) else it}
            val m=accept("obj $c"){ObjMesh.read(StringReader(text),10,10)}
            check(m);if(m!=null)accepted++
        }
        println("VERIFY fuzz OBJ cases=$CASES_OBJ accepted=$accepted")
    }

    @Test(timeout=300_000) fun stlReaderNeverCrashes(){
        val r=Random(0x6E0B_0003)
        val base=BinaryStlMesh.write(MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,1.0))),1e-6,10_000)
        var accepted=0
        repeat(CASES_STL){c->
            val b=when(c%3){
                0->base.copyOf().also{x->repeat(1+r.nextInt(6)){x[r.nextInt(x.size)]=r.nextInt(256).toByte()}}
                1->base.copyOf(r.nextInt(base.size+60))
                else->base.copyOf().also{ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(80,listOf(-1,0,11,12,13,Int.MAX_VALUE,r.nextInt())[r.nextInt(7)])}
            }
            val m=accept("stl $c"){BinaryStlMesh.read(b,1000)}
            check(m);if(m!=null)accepted++
        }
        println("VERIFY fuzz STL cases=$CASES_STL accepted=$accepted")
    }

    @Test fun meshConstructorsValidateArbitraryInput(){
        val r=Random(0x6E0B_0004)
        val values=doubleArrayOf(0.0,-0.0,1.0,-1e308,1e308,Double.MIN_VALUE,Double.NaN,Double.POSITIVE_INFINITY,6e6)
        repeat(CASES_CTOR){c->
            val v=DoubleArray(r.nextInt(13)){values[r.nextInt(values.size)]}
            val f=IntArray(r.nextInt(10)){r.nextInt(7)-1}
            val m=accept("ctor $c"){TriangleMesh(v,f)}
            if(m!=null){
                check(m)
                // Measurements on accepted meshes are finite or fail closed with IllegalArgumentException.
                accept("area $c"){MeshMeasurements.surfaceArea(m).also{assertTrue(it.isFinite())}}
                accept("topology $c"){MeshMeasurements.topology(m,0.0)}
                accept("volume $c"){MeshMeasurements.signedShellVolume(m)}
            }
        }
    }
}
