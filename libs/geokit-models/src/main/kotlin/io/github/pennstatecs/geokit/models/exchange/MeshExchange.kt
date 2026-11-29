package io.github.pennstatecs.geokit.models.exchange

import io.github.pennstatecs.geokit.models.mesh.*
import java.io.Reader
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Geometry-only OBJ triangle subset. No unit or axis inference, external resource
 * loading, polygon triangulation, materials, normals or texture coordinates.
 * Caller owns streams; these methods do not close or flush them. */
public object ObjMesh {
    public fun read(reader:Reader,maxVertices:Int,maxTriangles:Int):TriangleMesh {
        require(maxVertices in 0..Int.MAX_VALUE/3&&maxTriangles in 0..Int.MAX_VALUE/3)
        val vertices=ArrayList<MeshPoint>();val indices=ArrayList<Int>()
        val input=reader.buffered()
        val line=StringBuilder()
        fun parse(){
            val text=line.toString().substringBefore('#').trim()
            if(text.isEmpty())return
            val f=text.split(Regex("\\s+"))
            when(f[0]){
                "v"->{require(f.size==4&&vertices.size<maxVertices)
                    vertices.add(MeshPoint(f[1].toDouble(),f[2].toDouble(),f[3].toDouble()))}
                "f"->{require(f.size==4&&indices.size/3<maxTriangles)
                    for(token in f.drop(1)){
                        val i=token.toLong();require(i!=0L)
                        val index=if(i>0)i-1 else vertices.size.toLong()+i
                        require(index in 0 until vertices.size.toLong()){"OBJ index outside defined vertices"}
                        indices.add(index.toInt())
                    }}
                "o","g","s"->Unit
                else->throw IllegalArgumentException("Unsupported OBJ record: "+f[0])
            }
        }
        while(true){
            val c=input.read()
            if(c==-1){if(line.isNotEmpty())parse();break}
            if(c==10){parse();line.setLength(0)}
            else{require(line.length<65536){"OBJ line exceeds budget"};line.append(c.toChar())}
        }
        val xyz=DoubleArray(vertices.size*3)
        vertices.forEachIndexed{i,v->xyz[3*i]=v.x;xyz[3*i+1]=v.y;xyz[3*i+2]=v.z}
        return TriangleMesh(xyz,indices.toIntArray())
    }
    public fun write(mesh:TriangleMesh,writer:Writer):Unit {
        for(i in 0 until mesh.vertexCount){
            val v=mesh.vertex(i);writer.write("v ${v.x} ${v.y} ${v.z}\n")
        }
        val idx=mesh.indices()
        for(i in idx.indices step 3)writer.write("f ${idx[i]+1} ${idx[i+1]+1} ${idx[i+2]+1}\n")
    }
}

/** Binary STL geometry subset. No units, color extensions or ASCII STL.
 * Stored normals are ignored on read; indices are not shared between facets. */
public object BinaryStlMesh {
    public fun read(bytes:ByteArray,maxTriangles:Int):TriangleMesh {
        require(maxTriangles in 0..Int.MAX_VALUE/9&&bytes.size>=84)
        val input=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        input.position(80)
        val count=input.int.toLong() and 0xffffffffL
        require(count<=maxTriangles&&84L+50L*count==bytes.size.toLong()){"Invalid STL length or triangle budget"}
        val xyz=DoubleArray(count.toInt()*9)
        for(i in 0 until count.toInt()){
            input.position(input.position()+12)
            for(j in 0..8){val v=input.float.toDouble();require(v.isFinite());xyz[9*i+j]=v}
            require(input.short.toInt()==0){"Unsupported STL attribute data"}
        }
        return TriangleMesh(xyz,IntArray(count.toInt()*3){it})
    }

    /** Maximum Euclidean rounding error in input units; rejects collapsed/reoriented
     * nondegenerate triangles. Output budget does not bound peak heap. */
    public fun write(mesh:TriangleMesh,maxPositionError:Double,maxBytes:Int):ByteArray {
        require(maxPositionError.isFinite()&&maxPositionError>=0&&maxBytes>=84)
        val size=84L+50L*mesh.triangleCount
        require(size<=maxBytes&&size<=Int.MAX_VALUE-8L)
        val out=ByteBuffer.allocate(size.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.position(80);out.putInt(mesh.triangleCount)
        fun rounded(p:MeshPoint):MeshPoint {
            val q=MeshPoint(p.x.toFloat().toDouble(),p.y.toFloat().toDouble(),p.z.toFloat().toDouble())
            require((p-q).norm()<=maxPositionError){"STL coordinate precision budget exceeded"}
            return q
        }
        fun put(p:MeshPoint){out.putFloat(p.x.toFloat()).putFloat(p.y.toFloat()).putFloat(p.z.toFloat())}
        for(i in 0 until mesh.triangleCount){
            val t=mesh.triangle(i)
            val a=rounded(t.a);val b=rounded(t.b);val c=rounded(t.c)
            val old=t.normal();val n=MeshTriangle(a,b,c).normal()
            require(old==null||n!=null&&old.dot(n)>0){"STL rounding collapses or reverses triangle"}
            put(n?:MeshPoint(0.0,0.0,0.0));put(a);put(b);put(c);out.putShort(0)
        }
        return out.array()
    }
}
