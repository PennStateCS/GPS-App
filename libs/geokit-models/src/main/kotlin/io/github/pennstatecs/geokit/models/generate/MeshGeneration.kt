package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Static procedural geometry. Cartesian coordinates and lengths use caller units.
 * No geographic location or AR placement is inferred.
 */
public object MeshGeneration {
    /** Closed axis-aligned box with outward triangle winding. */
    public fun box(bounds:MeshBox):TriangleMesh {
        val a=bounds.min;val b=bounds.max
        require(a.x<b.x&&a.y<b.y&&a.z<b.z)
        return TriangleMesh(doubleArrayOf(a.x,a.y,a.z,b.x,a.y,a.z,b.x,b.y,a.z,a.x,b.y,a.z,
            a.x,a.y,b.z,b.x,a.y,b.z,b.x,b.y,b.z,a.x,b.y,b.z),
            intArrayOf(0,2,1,0,3,2,4,5,6,4,6,7,0,1,5,0,5,4,1,2,6,1,6,5,2,3,7,2,7,6,3,0,4,3,4,7))
    }

    /** Straight faceted cylinder, with optional end caps. Axis runs from start to end.
     * Represents an outer utility envelope, not a hollow pipe or a hydraulic model.
     */
    public fun cylinder(start:MeshPoint,end:MeshPoint,radius:Double,sides:Int,capped:Boolean):TriangleMesh {
        require(radius.isFinite()&&radius>0&&sides in 3..4096)
        val axis=(end-start).unit()
        val helper=if(abs(axis.z)<0.9)MeshPoint(0.0,0.0,1.0)else MeshPoint(1.0,0.0,0.0)
        val u=helper.cross(axis).unit();val v=axis.cross(u).unit()
        val xyz=DoubleArray((2*sides+if(capped)2 else 0)*3)
        fun put(i:Int,q:MeshPoint){xyz[3*i]=q.x;xyz[3*i+1]=q.y;xyz[3*i+2]=q.z}
        val faces=IntArray((2*sides+if(capped)2*sides else 0)*3);var k=0
        fun face(a:Int,b:Int,c:Int){faces[k++]=a;faces[k++]=b;faces[k++]=c}
        for(i in 0 until sides){
            val angle=2*PI*i/sides
            val d=u*(radius*cos(angle))+v*(radius*sin(angle))
            put(i,start+d);put(sides+i,end+d)
        }
        if(capped){put(2*sides,start);put(2*sides+1,end)}
        for(i in 0 until sides){
            val j=(i+1)%sides
            face(i,j,sides+j);face(i,sides+j,sides+i)
            if(capped){face(2*sides,j,i);face(2*sides+1,sides+i,sides+j)}
        }
        return TriangleMesh(xyz,faces)
    }

    /** Independent cylinders along a route. Joints may overlap or have gaps; no
     * Boolean union, bends, or watertight solid is implied. Intended for visualization.
     */
    public fun pipeRoute(points:List<MeshPoint>,radius:Double,sides:Int,capped:Boolean,maxVertices:Int,maxTriangles:Int):TriangleMesh {
        require(points.size>=2&&radius.isFinite()&&radius>0&&sides in 3..4096)
        val n=points.size.toLong()-1
        require(n*(2*sides+if(capped)2 else 0)<=maxVertices&&
            n*(2*sides+if(capped)2*sides else 0)<=maxTriangles)
        require(maxVertices in 1..Int.MAX_VALUE/3&&maxTriangles in 1..Int.MAX_VALUE/3)
        return combine(points.zipWithNext().map{(a,b)->cylinder(a,b,radius,sides,capped)},maxVertices,maxTriangles)
    }

    /** Extrudes a strictly convex, simple XY polygon from bottom to bottom+height.
     * Input points must be in boundary order, without repeated closing point.
     * All input Z values must equal bottom; winding may be either direction.
     * Rejects collinear turns, concavity and self-intersecting order.
     */
    public fun extrudeConvex(polygon:List<MeshPoint>,height:Double):TriangleMesh {
        require(polygon.size in 3..4096&&height.isFinite()&&height>0)
        val n=polygon.size;val z=polygon.first().z
        require(polygon.all{it.z==z}&&polygon.toSet().size==n)
        require((z+height).isFinite()&&z+height>z)
        fun cross(a:MeshPoint,b:MeshPoint,c:MeshPoint):Double{
            val u=b-a;val v=c-a
            return (u.x*v.y-u.y*v.x).also{require(it.isFinite())}
        }
        val sign=if(cross(polygon[0],polygon[1],polygon[2])>0)1 else -1
        // Every other vertex must lie strictly on the same side of every edge.
        // This rejects star polygons that pass a local-turn-only convexity check.
        for(i in 0 until n)for(j in 0 until n){
            val next=(i+1)%n
            if(j!=i&&j!=next)require(cross(polygon[i],polygon[next],polygon[j])*sign>0){"Not a strictly convex boundary"}
        }
        val ring=if(sign>0)polygon else polygon.reversed()
        val xyz=DoubleArray(6*n)
        for(i in 0 until n){val q=ring[i];xyz[3*i]=q.x;xyz[3*i+1]=q.y;xyz[3*i+2]=z
            xyz[3*(i+n)]=q.x;xyz[3*(i+n)+1]=q.y;xyz[3*(i+n)+2]=z+height}
        val faces=IntArray((4*n-4)*3);var k=0
        fun face(a:Int,b:Int,c:Int){faces[k++]=a;faces[k++]=b;faces[k++]=c}
        for(i in 1 until n-1){face(0,i+1,i);face(n,n+i,n+i+1)}
        for(i in 0 until n){val j=(i+1)%n;face(i,j,n+j);face(i,n+j,n+i)}
        return TriangleMesh(xyz,faces)
    }

    /** Concatenates independent indexed meshes without welding. Explicit output budgets. */
    public fun combine(meshes:List<TriangleMesh>,maxVertices:Int,maxTriangles:Int):TriangleMesh {
        require(maxVertices in 0..Int.MAX_VALUE/3&&maxTriangles in 0..Int.MAX_VALUE/3)
        var nv=0L;var nt=0L
        for(m in meshes){nv+=m.vertexCount;nt+=m.triangleCount;require(nv<=maxVertices&&nt<=maxTriangles)}
        val xyz=DoubleArray(nv.toInt()*3);val faces=IntArray(nt.toInt()*3)
        var v=0;var f=0
        for(m in meshes){
            val positions=m.vertices();positions.copyInto(xyz,v*3)
            for(i in m.indices())faces[f++]=v+i
            v+=m.vertexCount
        }
        return TriangleMesh(xyz,faces)
    }
}
