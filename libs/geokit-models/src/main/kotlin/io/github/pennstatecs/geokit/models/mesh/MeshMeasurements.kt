package io.github.pennstatecs.geokit.models.mesh

import kotlin.math.*

/** Index-based topology diagnostics. Coincident vertices with different indices are not welded; see
 * [io.github.pennstatecs.geokit.models.analysis.MeshTopologyAnalysis] for optional welding, components and orientability.
 * Closed and consistently oriented is necessary, not sufficient, for a physical solid:
 * self-intersection, nested shells and vertex-manifoldness are not tested.
 */
public class MeshTopology internal constructor(
    public val boundaryEdges:Int,public val nonManifoldEdges:Int,
    public val inconsistentWindingEdges:Int,public val degenerateTriangles:Int,
    public val unusedVertices:Int
) {
    public val closedOrientedEdges:Boolean get()=boundaryEdges==0&&nonManifoldEdges==0&&inconsistentWindingEdges==0&&degenerateTriangles==0
}

/** Descriptive mesh measurements; units follow input coordinates. */
public object MeshMeasurements {
    /** Sum of triangle areas, including overlapping surfaces. */
    public fun surfaceArea(mesh:TriangleMesh):Double {
        var sum=0.0;var correction=0.0
        for(i in 0 until mesh.triangleCount){
            val x=mesh.triangle(i).area()-correction
            val next=sum+x;correction=(next-sum)-x;sum=next
        }
        require(sum.isFinite());return sum
    }
    /** Surface-area-weighted centroid, null for zero area. Not a solid centre of mass. */
    public fun surfaceCentroid(mesh:TriangleMesh):MeshPoint? {
        var total=0.0
        var mean:MeshPoint?=null
        for(i in 0 until mesh.triangleCount){
            val tri=mesh.triangle(i);val a=tri.area()
            if(a==0.0)continue
            total+=a;require(total.isFinite())
            val p=tri.centroid();val old=mean
            mean=if(old==null)p else old+(p-old)*(a/total)
        }
        return mean
    }
    /** Degeneracy threshold is an absolute triangle area in squared input units. */
    public fun topology(mesh:TriangleMesh,minTriangleArea:Double):MeshTopology {
        require(minTriangleArea.isFinite()&&minTriangleArea>=0)
        class Edge(var count:Int=0,var balance:Int=0)
        val edges=HashMap<Long,Edge>()
        val used=BooleanArray(mesh.vertexCount)
        val idx=mesh.indices()
        var degenerate=0
        for(i in 0 until mesh.triangleCount){
            val a=idx[3*i];val b=idx[3*i+1];val c=idx[3*i+2]
            used[a]=true;used[b]=true;used[c]=true
            if(a==b||b==c||a==c||mesh.triangle(i).area()<=minTriangleArea){degenerate++;continue}
            fun edge(u:Int,v:Int){
                val key=(min(u,v).toLong() shl 32) or max(u,v).toLong()
                val e=edges.getOrPut(key){Edge()}
                e.count++;e.balance+=if(u<v)1 else -1
            }
            edge(a,b);edge(b,c);edge(c,a)
        }
        return MeshTopology(edges.values.count{it.count==1},edges.values.count{it.count>2},
            edges.values.count{it.count==2&&it.balance!=0},degenerate,used.count{!it})
    }
    /** Algebraic signed shell volume, not certified enclosed volume. Null unless all
     * indexed edges are closed and consistently oriented and all triangles nondegenerate.
     * Caller must independently establish a non-self-intersecting solid and shell orientation.
     * A translated origin limits cancellation for large absolute coordinates.
     */
    public fun signedShellVolume(mesh:TriangleMesh):Double? {
        if(mesh.triangleCount==0||!topology(mesh,0.0).closedOrientedEdges)return null
        val origin=mesh.triangle(0).a
        var sum=0.0;var correction=0.0
        for(i in 0 until mesh.triangleCount){
            val t=mesh.triangle(i)
            val term=(t.a-origin).dot((t.b-origin).cross(t.c-origin))/6.0
            val x=term-correction;val next=sum+x;correction=(next-sum)-x;sum=next
        }
        require(sum.isFinite());return sum
    }
}
