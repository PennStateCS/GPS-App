package io.github.pennstatecs.geokit.models.optimize

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Lower-bound packed geometry sizes, not JVM heap or renderer peak memory. */
public class MeshMemoryEstimate internal constructor(public val doublePositionBytes:Long,
    public val floatPositionBytes:Long,public val indexBytes:Long) {
    public val packedMeshBytes:Long get()=doublePositionBytes+indexBytes
    public val packedRenderBytes:Long get()=floatPositionBytes+indexBytes
}

/** Actual float32 vertex conversion errors in the input coordinate units.
 * Nonfinite float conversions are counted separately and have no finite error. */
public class MeshPrecisionReport internal constructor(public val maximumError:Double?,
    public val rmsError:Double?,public val unrepresentableVertices:Int,public val verticesOverTolerance:Int,
    public val collapsedTriangles:Int,public val reversedTriangles:Int)

/**
 * Lower-bound geometry measurements over a [TriangleMesh]. [memory] estimates packed vertex and index
 * sizes (not JVM heap or renderer peak memory); [floatPrecision] measures the error of converting the
 * double-precision vertices to float32 — maximum and RMS error in the input units, plus counts of
 * unrepresentable vertices, vertices over a tolerance, and triangles that collapse or reverse
 * orientation after conversion.
 */
public object MeshDiagnostics {
    public fun memory(mesh:TriangleMesh):MeshMemoryEstimate =
        MeshMemoryEstimate(mesh.vertexCount.toLong()*24,mesh.vertexCount.toLong()*12,mesh.triangleCount.toLong()*12)

    public fun floatPrecision(mesh:TriangleMesh,tolerance:Double):MeshPrecisionReport {
        require(tolerance.isFinite()&&tolerance>=0)
        val converted=arrayOfNulls<MeshPoint>(mesh.vertexCount)
        var invalid=0;var over=0;var count=0;var scale=0.0;var sum=0.0
        for(i in converted.indices){
            val p=mesh.vertex(i);val x=p.x.toFloat();val y=p.y.toFloat();val z=p.z.toFloat()
            if(!x.isFinite()||!y.isFinite()||!z.isFinite()){invalid++;continue}
            val q=MeshPoint(x.toDouble(),y.toDouble(),z.toDouble());converted[i]=q
            val d=(p-q).norm();count++;if(d>tolerance)over++
            if(d>scale){val r=scale/d;sum=1+sum*r*r;scale=d}
            else if(scale>0){val r=d/scale;sum+=r*r}
        }
        val idx=mesh.indices();var collapsed=0;var reversed=0
        for(i in 0 until mesh.triangleCount){
            val a=converted[idx[3*i]]?:continue
            val b=converted[idx[3*i+1]]?:continue
            val c=converted[idx[3*i+2]]?:continue
            val original=mesh.triangle(i).normal()?:continue
            val n=MeshTriangle(a,b,c).normal()
            if(n==null)collapsed++ else if(original.dot(n)<=0)reversed++
        }
        return MeshPrecisionReport(scale.takeIf{count>0},if(count==0)null else scale*sqrt(sum/count),
            invalid,over,collapsed,reversed)
    }
}

/** Cleanup result; triangle indices and vertices are remapped. No attributes retained. */
public class MeshCleanupResult internal constructor(public val mesh:TriangleMesh,
    public val weldedVertices:Int,public val unusedVerticesRemoved:Int,
    public val degenerateTrianglesRemoved:Int,public val duplicateTrianglesRemoved:Int)

/** Geometry-only cleanup. Exact welding ignores signed zero, not near-coincident points.
 * Duplicate removal treats opposite winding as distinct by default. No topology repair. */
public object MeshCleanup {
    public fun clean(mesh:TriangleMesh,weldExact:Boolean,minArea:Double,removeDuplicates:Boolean,
        ignoreWinding:Boolean):MeshCleanupResult {
        require(minArea.isFinite()&&minArea>=0)
        val points=ArrayList<MeshPoint>();val map=HashMap<MeshPoint,Int>()
        val remap=IntArray(mesh.vertexCount)
        for(i in remap.indices){
            val v=mesh.vertex(i)
            val p=MeshPoint(if(v.x==0.0)0.0 else v.x,if(v.y==0.0)0.0 else v.y,if(v.z==0.0)0.0 else v.z)
            remap[i]=if(weldExact)map.getOrPut(p){points.add(p);points.lastIndex}
                else {points.add(p);points.lastIndex}
        }
        val welded=mesh.vertexCount-points.size
        data class Key(val a:Int,val b:Int,val c:Int)
        val seen=HashSet<Key>();val idx=mesh.indices()
        val out=IntArray(idx.size);var k=0;var degenerate=0;var duplicates=0
        for(i in idx.indices step 3){
            val a=remap[idx[i]];val b=remap[idx[i+1]];val c=remap[idx[i+2]]
            if(a==b||b==c||c==a||MeshTriangle(points[a],points[b],points[c]).area()<=minArea){degenerate++;continue}
            val key=if(ignoreWinding){
                val s=intArrayOf(a,b,c);s.sort();Key(s[0],s[1],s[2])
            }else when(minOf(a,b,c)){a->Key(a,b,c);b->Key(b,c,a);else->Key(c,a,b)}
            if(removeDuplicates&&!seen.add(key)){duplicates++;continue}
            out[k++]=a;out[k++]=b;out[k++]=c
        }
        val used=BooleanArray(points.size)
        for(i in 0 until k)used[out[i]]=true
        val next=IntArray(points.size);val n=used.count{it}
        val xyz=DoubleArray(n*3);var j=0
        for(i in points.indices)if(used[i]){
            val p=points[i];next[i]=j;xyz[3*j]=p.x;xyz[3*j+1]=p.y;xyz[3*j+2]=p.z;j++
        }
        val faces=IntArray(k){next[out[it]]}
        return MeshCleanupResult(TriangleMesh(xyz,faces),welded,points.size-n,degenerate,duplicates)
    }

    /** Triangle components connected by shared vertex index, not spatial proximity.
     * Returns component labels in original triangle order. Unused vertices ignored. */
    public fun vertexConnectedComponents(mesh:TriangleMesh):IntArray {
        val parent=IntArray(mesh.vertexCount){it}
        fun find(v:Int):Int{var x=v;while(parent[x]!=x){parent[x]=parent[parent[x]];x=parent[x]};return x}
        fun join(a:Int,b:Int){val x=find(a);val y=find(b);if(x!=y)parent[maxOf(x,y)]=minOf(x,y)}
        val indices=mesh.indices()
        for(i in indices.indices step 3){join(indices[i],indices[i+1]);join(indices[i],indices[i+2])}
        val labels=HashMap<Int,Int>()
        return IntArray(mesh.triangleCount){i->labels.getOrPut(find(indices[3*i])){labels.size}}
    }
}
