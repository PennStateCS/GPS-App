package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*

/** Invertible affine placement, column-major renderer matrix. No CRS inference.
 * Queries return world distances even under nonuniform scale. */
public class PlacedMesh(private val index:MeshSpatialIndex, matrix:FloatArray) {
    private val m=matrix.map{it.toDouble()}.toDoubleArray()
    private val inverse:DoubleArray
    init {
        require(m.size==16&&m.all(Double::isFinite)&&m[3]==0.0&&m[7]==0.0&&m[11]==0.0&&m[15]==1.0)
        val a=MeshPoint(m[0],m[1],m[2]);val b=MeshPoint(m[4],m[5],m[6]);val c=MeshPoint(m[8],m[9],m[10])
        val scale=maxOf(a.norm(),b.norm(),c.norm());require(scale>0)
        val u=a*(1/scale);val v=b*(1/scale);val w=c*(1/scale)
        val det=u.dot(v.cross(w));require(kotlin.math.abs(det)>1e-12)
        val x=v.cross(w)*(1/det/scale);val y=w.cross(u)*(1/det/scale);val z=u.cross(v)*(1/det/scale)
        inverse=doubleArrayOf(x.x,x.y,x.z,y.x,y.y,y.z,z.x,z.y,z.z)
    }
    public fun toWorld(p:MeshPoint):MeshPoint=MeshPoint(m[0]*p.x+m[4]*p.y+m[8]*p.z+m[12],
        m[1]*p.x+m[5]*p.y+m[9]*p.z+m[13],m[2]*p.x+m[6]*p.y+m[10]*p.z+m[14])
    private fun inverseVector(p:MeshPoint):MeshPoint=MeshPoint(
        inverse[0]*p.x+inverse[1]*p.y+inverse[2]*p.z,
        inverse[3]*p.x+inverse[4]*p.y+inverse[5]*p.z,
        inverse[6]*p.x+inverse[7]*p.y+inverse[8]*p.z)
    public fun toLocal(p:MeshPoint):MeshPoint=inverseVector(p-MeshPoint(m[12],m[13],m[14]))
    public fun firstHit(ray:MeshRay,maxDistance:Double):PlacedMeshHit? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        val d=inverseVector(ray.direction);val factor=d.norm()
        val local=MeshRay(toLocal(ray.origin),d)
        val hit=index.firstHit(local,maxDistance*factor)?:return null
        val distance=hit.hit.distance/factor
        return PlacedMeshHit(hit.triangleIndex,toWorld(hit.hit.point),distance)
    }
}
/** A ray hit against a [PlacedMesh]: the source triangle index, the hit point in world coordinates,
 *  and the world-space distance along the ray. */
public class PlacedMeshHit internal constructor(public val triangleIndex:Int,public val point:MeshPoint,public val distance:Double)
