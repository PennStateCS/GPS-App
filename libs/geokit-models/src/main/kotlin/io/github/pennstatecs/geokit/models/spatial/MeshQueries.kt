package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Forward ray with normalized direction. Hit distances are in the mesh's coordinate units. */
public class MeshRay(public val origin:MeshPoint,direction:MeshPoint) {
    public val direction:MeshPoint=direction.unit()
    public fun at(distance:Double):MeshPoint {
        require(distance.isFinite()&&distance>=0);return origin+direction*distance
    }
}

/** Triangle hit, with two-sided intersection and original winding. */
public class TriangleHit internal constructor(public val distance:Double,public val point:MeshPoint,public val barycentric:Barycentric)

/** Mesh hit includes the original zero-based triangle index. */
public class MeshHit internal constructor(public val triangleIndex:Int,public val hit:TriangleHit)

/** Nearest point and unsigned Euclidean distance. */
public class NearestMeshPoint internal constructor(public val triangleIndex:Int,public val point:MeshPoint,public val distance:Double)

/** Stateless reference queries. Linear mesh traversal; no acceleration structure yet. */
public object MeshQueries {
    /** First ray-box entry distance, zero if the origin is inside; null for no intersection.
     * Parallel axes are handled without dividing by zero.
     */
    public fun boxEntry(ray:MeshRay,box:MeshBox,maxDistance:Double):Double? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        var near=0.0;var far=maxDistance
        val o=ray.origin;val d=ray.direction
        val a=doubleArrayOf(o.x,o.y,o.z);val b=doubleArrayOf(d.x,d.y,d.z)
        val lo=doubleArrayOf(box.min.x,box.min.y,box.min.z);val hi=doubleArrayOf(box.max.x,box.max.y,box.max.z)
        for(i in 0..2){
            if(b[i]==0.0){if(a[i]<lo[i]||a[i]>hi[i])return null;continue}
            val t0=(lo[i]-a[i])/b[i];val t1=(hi[i]-a[i])/b[i]
            near=max(near,min(t0,t1));far=min(far,max(t0,t1))
            if(near>far)return null
        }
        return near.takeIf{it.isFinite()}
    }
    /** Two-sided ray/triangle intersection. Rejects parallel and coplanar rays and
     * degenerate triangles. Parallel tolerance is relative to triangle edge lengths.
     * Includes boundary hits and distance zero; no implicit epsilon distance cutoff.
     * A hit whose computed point lies outside the triangle's bounding box by more than
     * [HIT_TOLERANCE] times (edge length + coordinate magnitude + distance) is rejected:
     * that only happens for nearly parallel rays, where the solve is too ill-conditioned
     * to locate the hit. This bound is what lets [MeshSpatialIndex] cull conservatively.
     */
    public fun intersectTriangle(ray:MeshRay,triangle:MeshTriangle,maxDistance:Double):TriangleHit? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        val e1=triangle.b-triangle.a;val e2=triangle.c-triangle.a
        val s=maxOf(e1.norm(),e2.norm())
        if(s==0.0)return null
        fun scaled(p:MeshPoint)=MeshPoint(p.x/s,p.y/s,p.z/s)
        val u=scaled(e1);val v=scaled(e2)
        val h=ray.direction.cross(v);val det=u.dot(h)
        if(abs(det)<=1e-14*u.norm()*v.norm())return null
        val q=scaled(ray.origin-triangle.a)
        val beta=q.dot(h)/det
        if(beta<0.0||beta>1.0)return null
        val k=q.cross(u);val gamma=ray.direction.dot(k)/det
        if(gamma<0.0||beta+gamma>1.0)return null
        val distance=(v.dot(k)/det)*s
        if(!distance.isFinite()||distance<0.0||distance>maxDistance)return null
        val weights=Barycentric(1-beta-gamma,beta,gamma)
        val point=ray.at(distance)
        val a=triangle.a;val b=triangle.b;val c=triangle.c
        val magnitude=maxOf(maxOf(abs(a.x),abs(a.y),abs(a.z)),maxOf(abs(b.x),abs(b.y),abs(b.z)),maxOf(abs(c.x),abs(c.y),abs(c.z)))
        val slack=HIT_TOLERANCE*(s+magnitude+distance)
        fun outside(v:Double,p:Double,q:Double,r:Double)=v<minOf(p,q,r)-slack||v>maxOf(p,q,r)+slack
        if(outside(point.x,a.x,b.x,c.x)||outside(point.y,a.y,b.y,c.y)||outside(point.z,a.z,b.z,c.z))return null
        return TriangleHit(distance,point,weights)
    }

    /** Relative slack used by [intersectTriangle]'s hit-point containment check. */
    internal const val HIT_TOLERANCE:Double=1e-9

    /** Conservative ray/box overlap for acceleration structures: the box is padded by
     * 4 x [HIT_TOLERANCE] times (box extent + coordinate magnitude + origin distance) so every hit
     * [intersectTriangle] can accept inside the box is never culled by rounding. */
    internal fun overlapsPadded(ray:MeshRay,box:MeshBox,maxDistance:Double):Boolean {
        val o=ray.origin;val d=ray.direction
        val ext=box.size().let{maxOf(it.x,it.y,it.z)}
        val mag=maxOf(maxOf(abs(box.min.x),abs(box.min.y),abs(box.min.z)),maxOf(abs(box.max.x),abs(box.max.y),abs(box.max.z)))
        val centre=box.centre()
        val reach=hypot(hypot(o.x-centre.x,o.y-centre.y),o.z-centre.z)
        val pad=4*HIT_TOLERANCE*(3*ext+mag+reach)
        var near=0.0;var far=maxDistance
        val a=doubleArrayOf(o.x,o.y,o.z);val b=doubleArrayOf(d.x,d.y,d.z)
        val lo=doubleArrayOf(box.min.x-pad,box.min.y-pad,box.min.z-pad)
        val hi=doubleArrayOf(box.max.x+pad,box.max.y+pad,box.max.z+pad)
        for(i in 0..2){
            if(b[i]==0.0){if(a[i]<lo[i]||a[i]>hi[i])return false;continue}
            val t0=(lo[i]-a[i])/b[i];val t1=(hi[i]-a[i])/b[i]
            near=max(near,min(t0,t1));far=min(far,max(t0,t1))
            if(near>far)return false
        }
        return true
    }
    /** Nearest forward hit. Ties select the first triangle in index order. */
    public fun firstHit(mesh:TriangleMesh,ray:MeshRay,maxDistance:Double):MeshHit? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        var best:MeshHit?=null;var limit=maxDistance
        for(i in 0 until mesh.triangleCount){
            val h=intersectTriangle(ray,mesh.triangle(i),limit)?:continue
            if(best==null||h.distance<limit){best=MeshHit(i,h);limit=h.distance}
        }
        return best
    }
    /** Closest point over all triangles, including degenerate ones. Ties select first index. */
    public fun nearestPoint(mesh:TriangleMesh,point:MeshPoint,maxDistance:Double):NearestMeshPoint? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        var best:NearestMeshPoint?=null;var limit=maxDistance
        for(i in 0 until mesh.triangleCount){
            val p=mesh.triangle(i).closestPoint(point);val d=(p-point).norm()
            if(d<=limit&&(best==null||d<limit)){best=NearestMeshPoint(i,p,d);limit=d}
        }
        return best
    }
}
