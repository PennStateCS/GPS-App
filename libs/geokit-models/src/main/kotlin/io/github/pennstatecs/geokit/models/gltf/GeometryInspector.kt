package io.github.pennstatecs.geokit.models.gltf

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.optimize.*
import java.io.File

/** Optional bounded static geometry inspection. Unsupported assets are not invalid render assets. */
public class GeometryInspection internal constructor(public val bounds:MeshBox?,
    public val topology:MeshTopology,public val memory:MeshMemoryEstimate,
    public val precision:MeshPrecisionReport)

/**
 * Bounded, read-only static inspection of a GLB's geometry — bounds, topology, a packed-memory
 * estimate and a float32 precision report, returned together as a [GeometryInspection]. Enforces the
 * byte, vertex and triangle budgets while reading and returns null for a non-GLB file, one outside
 * the budgets, or any read failure (an unsupported asset is not a broken render asset). The budgets
 * bound the geometry read, not total JVM heap.
 */
public object GeometryInspector {
    /** Null means inspection unavailable. Budgets do not bound total JVM heap. */
    public fun inspect(file:File,maxBytes:Int,maxVertices:Int,maxTriangles:Int,tolerance:Double):GeometryInspection? {
        require(maxBytes>0&&maxVertices>0&&maxTriangles>0&&tolerance.isFinite()&&tolerance>=0)
        if(!file.extension.equals("glb",true))return null
        return try {
            val size=file.length()
            if(size !in 1L..maxBytes.toLong())return null
            val bytes=file.inputStream().use { input ->
                val data=ByteArray(size.toInt());var offset=0
                while(offset<data.size){
                    val n=input.read(data,offset,data.size-offset)
                    if(n<=0)return null
                    offset+=n
                }
                if(input.read()!=-1)return null
                data
            }
            val mesh=GlbMeshReader.read(bytes,maxVertices,maxTriangles)
            GeometryInspection(mesh.bounds(),MeshMeasurements.topology(mesh,0.0),
                MeshDiagnostics.memory(mesh),MeshDiagnostics.floatPrecision(mesh,tolerance))
        }catch(e:Exception){null}
    }
}
