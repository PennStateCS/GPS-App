package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Plane specified by a point and normalized normal. Signed distances use input units. */
public class MeshPlane(public val origin:MeshPoint,normal:MeshPoint) {
    public val normal:MeshPoint=normal.unit()
    public fun signedDistance(point:MeshPoint):Double=(point-origin).dot(normal)
}

/** Segment on a section plane, retaining the original source triangle index. */
public class SectionSegment internal constructor(public val triangleIndex:Int,
    public val start:MeshPoint,public val end:MeshPoint) {
    public val length:Double get()=(end-start).norm()
}

/** Triangle-wise section result. Coplanar faces and isolated touches are explicitly
 * counted, not converted into invented contour lines. Shared edges may duplicate.
 */
public class MeshSection internal constructor(segments:List<SectionSegment>,
    public val coplanarTriangles:Int,public val pointTouches:Int) {
    public val segments:List<SectionSegment> = java.util.Collections.unmodifiableList(ArrayList(segments))
}

/**
 * Cross-sections a [TriangleMesh] with a [MeshPlane]: intersects every triangle independently and
 * returns the raw [SectionSegment]s as a [MeshSection], counting coplanar faces and single-point
 * touches rather than inventing contour lines from them. No joining, welding or ordering is done and
 * shared edges may appear twice — the caller stitches segments into contours. Output is fail-closed
 * by a maximum-segment budget.
 */
public object MeshSections {
    /** Intersect every triangle with a plane. tolerance is an absolute plane distance;
     * vertices within tolerance are projected onto the plane. No joining or welding.
     * Degenerate triangles are ignored. maxSegments is a fail-closed output budget.
     */
    public fun intersect(mesh:TriangleMesh,plane:MeshPlane,tolerance:Double,maxSegments:Int):MeshSection {
        require(tolerance.isFinite()&&tolerance>=0&&maxSegments>0)
        val segments=ArrayList<SectionSegment>();var coplanar=0;var touches=0
        for(i in 0 until mesh.triangleCount){
            val tri=mesh.triangle(i)
            if(tri.normal()==null)continue
            val v=listOf(tri.a,tri.b,tri.c)
            val d=DoubleArray(3){plane.signedDistance(v[it])}
            val s=IntArray(3){when{d[it]>tolerance->1;d[it]< -tolerance->-1;else->0}}
            if(s.all{it==0}){coplanar++;continue}
            if(s.all{it>0}||s.all{it<0})continue
            val points=ArrayList<MeshPoint>(3)
            for(k in 0..2){
                if(s[k]==0)points.add(v[k]-plane.normal*d[k])
                val j=(k+1)%3
                if(s[k]*s[j]<0){
                    val a=abs(d[k]);val b=abs(d[j]);val scale=max(a,b)
                    val f=(a/scale)/(a/scale+b/scale)
                    val q=v[k]+(v[j]-v[k])*f
                    points.add(q-plane.normal*plane.signedDistance(q))
                }
            }
            if(points.size==1){touches++;continue}
            if(points.size==2){
                if((points[1]-points[0]).norm()==0.0){touches++;continue}
                require(segments.size<maxSegments){"Section segment budget exceeded"}
                segments.add(SectionSegment(i,points[0],points[1]))
            }
        }
        return MeshSection(segments,coplanar,touches)
    }
}
