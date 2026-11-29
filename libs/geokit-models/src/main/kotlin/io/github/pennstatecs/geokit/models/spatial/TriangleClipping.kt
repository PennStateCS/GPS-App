package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Convex polygon clipping of a triangle against a plane. Output vertices retain
 * input winding. No cap generation or mesh welding. Points on the plane are included.
 */
public object TriangleClipping {
    public fun clip(triangle:MeshTriangle,plane:MeshPlane,keepPositive:Boolean):List<MeshPoint> {
        val vertices=listOf(triangle.a,triangle.b,triangle.c)
        val distances=vertices.map{plane.signedDistance(it)*(if(keepPositive)1.0 else -1.0)}
        val out=ArrayList<MeshPoint>(4)
        fun append(p:MeshPoint){if(out.lastOrNull()!=p)out.add(p)}
        for(i in 0..2){
            val j=(i+1)%3;val a=distances[i];val b=distances[j]
            if(a>=0)append(vertices[i])
            if(a>0&&b<0||a<0&&b>0){
                val x=abs(a);val y=abs(b);val scale=max(x,y)
                val f=(x/scale)/(x/scale+y/scale)
                val q=vertices[i]+(vertices[j]-vertices[i])*f
                append(q-plane.normal*plane.signedDistance(q))
            }
        }
        if(out.size>1&&out.first()==out.last())out.removeAt(out.lastIndex)
        return java.util.Collections.unmodifiableList(out)
    }
}
