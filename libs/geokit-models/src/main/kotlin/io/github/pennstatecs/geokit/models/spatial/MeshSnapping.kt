package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*

/** Exact static geometry correspondence. Local coordinates refer to the flattened authored scene;
 * world coordinates refer to the renderer's current affine transform, not surveyed coordinates. */
public class MeshSnapping(public val mesh:TriangleMesh, leafSize:Int = 8) {
    private val index=MeshSpatialIndex(mesh,leafSize)
    /** How [select] snaps a surface hit: to the raw surface point, the nearest vertex, the nearest
     *  point on an edge, or an edge midpoint. */
    public enum class Snap { SURFACE, VERTEX, EDGE, EDGE_MIDPOINT }
    /** A snap result: the point in flattened-local and renderer-world coordinates, its source triangle
     *  index, the ray distance to the surface hit, the snap displacement in world metres, and the
     *  [Snap] mode used. */
    public data class Selection(val local:MeshPoint,val world:MeshPoint,val triangleIndex:Int,
        val rayDistanceM:Double,val snapDisplacementM:Double,val snap:Snap)

    public fun distance(matrix:FloatArray,ray:MeshRay):Double =
        PlacedMesh(index,matrix).firstHit(ray,Double.POSITIVE_INFINITY)?.distance?:Double.POSITIVE_INFINITY

    /** Snaps only within the hit triangle, not to arbitrary occluded nearby triangles.
     * Distance and edge projection are evaluated in world metres. An excessive snap
     * returns null rather than silently accepting the surface point. */
    public fun select(matrix:FloatArray,ray:MeshRay,snap:Snap,maxSnapM:Double):Selection? {
        require(maxSnapM.isFinite()&&maxSnapM>=0)
        val placed=PlacedMesh(index,matrix)
        val hit=placed.firstHit(ray,Double.POSITIVE_INFINITY)?:return null
        val triangle=mesh.triangle(hit.triangleIndex)
        val local=placed.toLocal(hit.point)
        if(snap==Snap.SURFACE)return Selection(local,hit.point,hit.triangleIndex,hit.distance,0.0,snap)
        val corners=listOf(triangle.a,triangle.b,triangle.c)
        val candidates=when(snap){
            Snap.VERTEX->corners
            Snap.EDGE_MIDPOINT->corners.indices.map{i->(corners[i]+corners[(i+1)%3])*.5}
            Snap.EDGE->corners.indices.map{i->
                val a=corners[i];val b=corners[(i+1)%3]
                val aw=placed.toWorld(a);val bw=placed.toWorld(b);val d=bw-aw
                val den=d.dot(d)
                val u=if(den>0&&den.isFinite())((hit.point-aw).dot(d)/den).coerceIn(0.0,1.0)else 0.0
                a+(b-a)*u
            }
            Snap.SURFACE->error("Handled above")
        }
        val best=candidates.minByOrNull{(placed.toWorld(it)-hit.point).norm()}?:return null
        val world=placed.toWorld(best);val displacement=(world-hit.point).norm()
        if(displacement>maxSnapM)return null
        return Selection(best,world,hit.triangleIndex,hit.distance,displacement,snap)
    }
}
