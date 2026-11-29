package io.github.pennstatecs.geokit.models.gltf

import io.github.pennstatecs.geokit.models.mesh.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/** Position-only static GLB 2.0 export. Caller supplies glTF-compatible axes and metres.
 * No georeference or application placement is inferred. Uses unsigned 32-bit indices.
 */
public object GlbMeshWriter {
    /** Maximum Euclidean float32 vertex rounding error is in source units.
     * Rejects nonfinite converted positions and collapsed nondegenerate triangles.
     * maxBytes bounds final encoded output, not total peak memory.
     */
    public fun write(mesh:TriangleMesh,maxPositionErrorM:Double,maxBytes:Int):ByteArray {
        return writeColored(mesh,maxPositionErrorM,maxBytes,null)
    }

    /** Optional uniform linear RGBA base color; no texture or vertex attributes. */
    public fun writeColored(mesh:TriangleMesh,maxPositionErrorM:Double,maxBytes:Int,color:GlbColor?):ByteArray {
        require(maxPositionErrorM.isFinite()&&maxPositionErrorM>=0&&maxBytes>0)
        require(mesh.vertexCount>0&&mesh.triangleCount>0)
        val posBytes=mesh.vertexCount.toLong()*12
        val indexBytes=mesh.triangleCount.toLong()*12
        val binBytes=posBytes+indexBytes
        require(binBytes+28<=maxBytes)
        val xyz=mesh.vertices()
        val rounded=FloatArray(xyz.size)
        val lo=DoubleArray(3){Double.POSITIVE_INFINITY}
        val hi=DoubleArray(3){Double.NEGATIVE_INFINITY}
        for(i in xyz.indices step 3){
            for(k in 0..2){
                val f=xyz[i+k].toFloat()
                require(f.isFinite()){"Position exceeds float32"}
                rounded[i+k]=f
                lo[k]=min(lo[k],f.toDouble());hi[k]=max(hi[k],f.toDouble())
            }
            val error=hypot(hypot(xyz[i]-rounded[i],xyz[i+1]-rounded[i+1]),xyz[i+2]-rounded[i+2])
            require(error<=maxPositionErrorM){"Float32 position error exceeds budget; rebase mesh first"}
        }
        val indices=mesh.indices()
        fun point(i:Int)=MeshPoint(rounded[3*i].toDouble(),rounded[3*i+1].toDouble(),rounded[3*i+2].toDouble())
        for(i in 0 until mesh.triangleCount){
            val original=mesh.triangle(i).normal()
            if(original!=null){
                val n=MeshTriangle(point(indices[3*i]),point(indices[3*i+1]),point(indices[3*i+2])).normal()
                require(n!=null&&original.dot(n)>0){"Float32 rounding collapses or reverses a triangle"}
            }
        }
        val materialRef=if(color==null)"" else ",\"material\":0"
        val materials=if(color==null)"" else ""","materials":[{"pbrMetallicRoughness":{"baseColorFactor":[${color.red},${color.green},${color.blue},${color.alpha}],"metallicFactor":0,"roughnessFactor":1},"alphaMode":"${if(color.alpha<1) "BLEND" else "OPAQUE"}"}]"""
        val json="""{"asset":{"version":"2.0","generator":"GeoKit"},"buffers":[{"byteLength":$binBytes}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":$posBytes,"target":34962},{"buffer":0,"byteOffset":$posBytes,"byteLength":$indexBytes,"target":34963}],"accessors":[{"bufferView":0,"componentType":5126,"count":${mesh.vertexCount},"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},{"bufferView":1,"componentType":5125,"count":${indices.size},"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1,"mode":4$materialRef}]}]$materials,"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}"""
        val text=json.toByteArray(Charsets.UTF_8)
        val padded=(text.size+3)/4*4
        val total=28L+padded+binBytes
        require(total<=maxBytes&&total<=Int.MAX_VALUE-8L){"GLB output budget exceeded"}
        val out=ByteBuffer.allocate(total.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67).putInt(2).putInt(total.toInt())
        out.putInt(padded).putInt(0x4E4F534A).put(text)
        repeat(padded-text.size){out.put(32.toByte())}
        out.putInt(binBytes.toInt()).putInt(0x004E4942)
        for(v in rounded)out.putFloat(v)
        for(i in indices)out.putInt(i)
        return out.array()
    }
}

/** Linear RGBA components in [0,1]. */
public class GlbColor(public val red:Double,public val green:Double,public val blue:Double,public val alpha:Double) {
    init {require(listOf(red,green,blue,alpha).all{it in 0.0..1.0})}
}
