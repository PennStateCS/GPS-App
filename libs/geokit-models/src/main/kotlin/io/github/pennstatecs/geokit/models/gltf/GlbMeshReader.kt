package io.github.pennstatecs.geokit.models.gltf

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs

/**
 * Static triangle extraction from embedded, uncompressed GLB 2.0 geometry.
 * Flattens the selected scene into its authored Cartesian frame, including node TRS/matrices.
 * Does not infer geographic reference, change axes, or apply application placement.
 * Unsupported geometry fails the entire extraction rather than returning a misleading partial mesh.
 * Caller owns the input bytes and must not mutate them during extraction.
 */
public object GlbMeshReader {
    /** Maximum JSON array/object nesting accepted before parsing (glTF needs fewer than 10 levels;
     * the limit leaves room for deep `extras` while keeping the recursive JSON parser's stack bounded). */
    private const val MAX_JSON_NESTING: Int = 128

    /** Explicit output limits include repeated node instances. Input JSON is capped separately
     * (8 MiB, and at most 128 levels of array/object nesting).
     * Every rejection, including malformed or incomplete JSON, is an [IllegalArgumentException]. */
    public fun read(bytes:ByteArray,maxVertices:Int,maxTriangles:Int):TriangleMesh {
        require(maxVertices in 1..(Int.MAX_VALUE/3)&&maxTriangles in 1..(Int.MAX_VALUE/3))
        val glb=requireNotNull(GlbContainer.parse(bytes)){"Invalid GLB container"}
        val json=requireNotNull(glb.json)
        require(json.length<=8*1024*1024){"GLB JSON exceeds extraction budget"}
        val bin=requireNotNull(glb.bin){"Embedded BIN required"}
        val text=glb.text(json)
        require(nestingWithin(text,MAX_JSON_NESTING)){"GLB JSON nesting exceeds $MAX_JSON_NESTING"}
        return try { extract(bytes,bin,text,maxVertices,maxTriangles) }
            catch(e:JSONException){ throw IllegalArgumentException("Invalid or incomplete glTF JSON: "+e.message,e) }
    }

    /** Structural nesting depth outside string literals; no allocation or recursion. */
    private fun nestingWithin(text:String,limit:Int):Boolean {
        var depth=0;var inString=false;var escaped=false
        for(ch in text){
            if(inString){
                if(escaped)escaped=false else if(ch=='\\')escaped=true else if(ch=='"')inString=false
                continue
            }
            when(ch){
                '"'->inString=true
                '{','['->{depth++;if(depth>limit)return false}
                '}',']'->depth--
            }
        }
        return true
    }

    private fun extract(bytes:ByteArray,bin:GlbContainer.Chunk,text:String,maxVertices:Int,maxTriangles:Int):TriangleMesh {
        val r=JSONObject(text)
        require(r.getJSONObject("asset").getString("version")=="2.0")
        require((r.optJSONArray("extensionsRequired")?.length()?:0)==0){"Required extensions not supported by static reader"}
        require((r.optJSONArray("animations")?.length()?:0)==0){"Animated geometry not supported"}
        val buffers=r.getJSONArray("buffers")
        require(buffers.length()==1)
        val buffer=buffers.getJSONObject(0)
        require(!buffer.has("uri"))
        val declared=integer(buffer,"byteLength")
        require(declared in 0..bin.length.toLong())
        val views=r.getJSONArray("bufferViews")
        val accessors=r.getJSONArray("accessors")
        val meshes=r.getJSONArray("meshes")
        val nodes=r.getJSONArray("nodes")
        val scenes=r.getJSONArray("scenes")
        val roots=scenes.getJSONObject(index(r,"scene",0)).getJSONArray("nodes")
        data class Layout(val start:Int,val stride:Int,val count:Int,val component:Int)
        fun layout(ai:Int,position:Boolean):Layout {
            val a=accessors.getJSONObject(ai)
            require(!a.has("sparse")&&!a.optBoolean("normalized",false)&&!a.has("extensions"))
            val component=index(a,"componentType")
            require(if(position)component==5126&&a.getString("type")=="VEC3"
                else component in listOf(5121,5123,5125)&&a.getString("type")=="SCALAR")
            val width=when(component){5121->1;5123->2;else->4}
            val element=if(position)12 else width
            val v=views.getJSONObject(index(a,"bufferView"))
            require(index(v,"buffer")==0&&!v.has("extensions"))
            val offset=integer(v,"byteOffset",0);val length=integer(v,"byteLength")
            val inner=integer(a,"byteOffset",0);val count=integer(a,"count")
            val stride=integer(v,"byteStride",element.toLong())
            require(count in 1..Int.MAX_VALUE.toLong())
            require(stride>=element&&stride<=252&&stride%width==0L)
            require(position||!v.has("byteStride"))
            require(!position||stride%4==0L)
            require(offset<=declared&&length<=declared-offset&&inner<=length)
            require((offset+inner)%width==0L&&inner%width==0L)
            require(element<=length-inner&&(count-1)<=(length-inner-element)/stride)
            return Layout((bin.contentStart.toLong()+offset+inner).toInt(),stride.toInt(),count.toInt(),component)
        }
        // Count and validate first. Allocate primitive arrays once, never boxed per coordinate.
        data class Primitive(val position:Layout,val indices:Layout?,val world:DoubleArray,val flip:Boolean)
        val primitives=ArrayList<Primitive>()
        var vertexTotal=0L;var triangleTotal=0L
        val seen=HashSet<Int>()
        fun visit(ni:Int,parent:DoubleArray,depth:Int){
            require(depth<=256&&seen.add(ni)){"Cyclic or multiply-parented scene node"}
            val node=nodes.getJSONObject(ni)
            require(!node.has("skin")&&!node.has("weights")&&!node.has("extensions"))
            val world=Mat4.multiply(parent,matrix(node))
            require(world.all(Double::isFinite))
            val det=world[0]*(world[5]*world[10]-world[9]*world[6])-
                world[4]*(world[1]*world[10]-world[9]*world[2])+
                world[8]*(world[1]*world[6]-world[5]*world[2])
            require(det.isFinite())
            if(node.has("mesh")){
                val mesh=meshes.getJSONObject(index(node,"mesh"))
                require(!mesh.has("weights"))
                val ps=mesh.getJSONArray("primitives")
                for(i in 0 until ps.length()){
                    val q=ps.getJSONObject(i)
                    require(index(q,"mode",4)==4&&!q.has("targets")&&!q.has("extensions")){"Only static TRIANGLES supported"}
                    val pos=layout(index(q.getJSONObject("attributes"),"POSITION"),true)
                    val idx=if(q.has("indices"))layout(index(q,"indices"),false)else null
                    val n=idx?.count?:pos.count
                    require(n%3==0)
                    vertexTotal+=pos.count;triangleTotal+=n/3
                    require(vertexTotal<=maxVertices&&triangleTotal<=maxTriangles){"Mesh extraction budget exceeded"}
                    primitives.add(Primitive(pos,idx,world,det<0))
                }
            }
            val children=node.optJSONArray("children")?:JSONArray()
            for(i in 0 until children.length())visit(arrayIndex(children,i),world,depth+1)
        }
        for(i in 0 until roots.length())visit(arrayIndex(roots,i),Mat4.identity(),0)
        val vertices=DoubleArray(vertexTotal.toInt()*3)
        val faces=IntArray(triangleTotal.toInt()*3)
        var base=0;var out=0
        for(q in primitives){
            val pos=q.position
            for(i in 0 until pos.count){
                val a=pos.start+i*pos.stride
                fun coordinate(k:Int)=Float.fromBits(GlbContainer.readIntLE(bytes,a+4*k)).toDouble()
                val x=coordinate(0);val y=coordinate(1);val z=coordinate(2)
                require(x.isFinite()&&y.isFinite()&&z.isFinite())
                val v=Mat4.transformPoint(q.world,x,y,z)
                require(v.all(Double::isFinite))
                for(k in 0..2)vertices[3*(base+i)+k]=v[k]
            }
            val idx=q.indices
            fun vertex(i:Int):Int {
                if(idx==null)return base+i
                val a=idx.start+i*idx.stride
                val value=when(idx.component){
                    5121->(bytes[a].toInt() and 255).toLong()
                    5123->((bytes[a].toInt() and 255) or ((bytes[a+1].toInt() and 255) shl 8)).toLong()
                    else->GlbContainer.unsigned(GlbContainer.readIntLE(bytes,a))
                }
                require(value<pos.count){"Index outside POSITION accessor"}
                return base+value.toInt()
            }
            val n=idx?.count?:pos.count
            for(i in 0 until n step 3){
                faces[out++]=vertex(i)
                faces[out++]=vertex(i+if(q.flip)2 else 1)
                faces[out++]=vertex(i+if(q.flip)1 else 2)
            }
            base+=pos.count
        }
        return TriangleMesh(vertices,faces)
    }
    private fun number(v:Any?):Long {
        require(v is Number)
        val d=v.toDouble()
        require(d.isFinite()&&d>=0&&d<=Int.MAX_VALUE.toDouble()&&d==kotlin.math.floor(d))
        return d.toLong()
    }
    private fun integer(o:JSONObject,key:String,default:Long?=null):Long =
        if(!o.has(key)&&default!=null)default else number(o.get(key))
    private fun index(o:JSONObject,key:String,default:Int?=null):Int=integer(o,key,default?.toLong()).toInt()
    private fun arrayIndex(a:JSONArray,i:Int):Int=number(a.get(i)).toInt()
    private fun values(node:JSONObject,key:String,default:DoubleArray):DoubleArray {
        if(!node.has(key))return default
        val a=node.getJSONArray(key);require(a.length()==default.size)
        return DoubleArray(a.length()){i->
            val n=a.get(i);require(n is Number);n.toDouble().also{require(it.isFinite())}
        }
    }
    private fun matrix(node:JSONObject):DoubleArray {
        if(node.has("matrix")){
            require(!node.has("translation")&&!node.has("rotation")&&!node.has("scale"))
            val m=values(node,"matrix",Mat4.identity())
            require(m[3]==0.0&&m[7]==0.0&&m[11]==0.0&&m[15]==1.0){"Non-affine node matrix"}
            return m
        }
        val t=values(node,"translation",DoubleArray(3))
        val q=values(node,"rotation",doubleArrayOf(0.0,0.0,0.0,1.0))
        val s=values(node,"scale",doubleArrayOf(1.0,1.0,1.0))
        val n=q.sumOf{it*it}
        require(abs(n-1.0)<=1e-5){"Non-unit node quaternion"}
        val norm=kotlin.math.sqrt(n)
        return Mat4.trs(t,DoubleArray(4){q[it]/norm},s)
    }
}
