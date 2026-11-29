package io.github.pennstatecs.geokit.models.mesh

import kotlin.math.*

/** Finite double-precision Cartesian point or vector. The caller owns the frame and units. */
public data class MeshPoint(public val x:Double,public val y:Double,public val z:Double) {
    init { require(x.isFinite()&&y.isFinite()&&z.isFinite()) }
    public operator fun plus(b:MeshPoint):MeshPoint=MeshPoint(x+b.x,y+b.y,z+b.z)
    public operator fun minus(b:MeshPoint):MeshPoint=MeshPoint(x-b.x,y-b.y,z-b.z)
    public operator fun times(s:Double):MeshPoint=MeshPoint(x*s,y*s,z*s)
    public fun dot(b:MeshPoint):Double=(x*b.x+y*b.y+z*b.z).also{require(it.isFinite())}
    public fun cross(b:MeshPoint):MeshPoint=MeshPoint(y*b.z-z*b.y,z*b.x-x*b.z,x*b.y-y*b.x)
    public fun norm():Double=hypot(hypot(x,y),z).also{require(it.isFinite())}
    public fun unit():MeshPoint { val n=norm();require(n>0);return MeshPoint(x/n,y/n,z/n) }
}

/** Axis-aligned bounding box in the mesh's coordinate frame. */
public data class MeshBox(public val min:MeshPoint,public val max:MeshPoint) {
    init {require(min.x<=max.x&&min.y<=max.y&&min.z<=max.z)}
    public fun centre():MeshPoint=min*0.5+max*0.5
    public fun size():MeshPoint=max-min
}

/** Affine barycentric weights in vertex order, summing to one within roundoff.
 * Values need not lie within the triangle. */
public data class Barycentric(public val a:Double,public val b:Double,public val c:Double) {
    init {require(listOf(a,b,c).all(Double::isFinite))
        require(abs((a+b+c)-1.0)<=1e-12*maxOf(1.0,abs(a),abs(b),abs(c))) }
    public fun interpolate(v0:MeshPoint,v1:MeshPoint,v2:MeshPoint):MeshPoint=v0+(v1-v0)*b+(v2-v0)*c
}

/** Triangle with its original vertex winding. No implied up axis. */
public class MeshTriangle(public val a:MeshPoint,public val b:MeshPoint,public val c:MeshPoint) {
    public fun area():Double=0.5*(b-a).cross(c-a).norm()
    public fun normal():MeshPoint? {
        val n=(b-a).cross(c-a);return if(n.norm()==0.0)null else n.unit()
    }
    public fun centroid():MeshPoint=a+(b-a)*(1.0/3)+(c-a)*(1.0/3)
    /** Orthogonal projection onto the triangle plane; null for degenerate geometry, or when the
     * weights are not representable (a tiny triangle very far from [p] relative to its size). */
    public fun barycentric(p:MeshPoint):Barycentric? {
        val u=b-a;val v=c-a;val w=p-a
        val scale=maxOf(u.norm(),v.norm())
        if(scale==0.0)return null
        val wx=w.x/scale;val wy=w.y/scale;val wz=w.z/scale
        // Bounded so the cross/dot products below cannot overflow.
        if(!(abs(wx)<=1e300&&abs(wy)<=1e300&&abs(wz)<=1e300))return null
        val us=MeshPoint(u.x/scale,u.y/scale,u.z/scale)
        val vs=MeshPoint(v.x/scale,v.y/scale,v.z/scale)
        val ws=MeshPoint(wx,wy,wz)
        val n=us.cross(vs);val d=n.dot(n)
        if(d==0.0)return null
        val wv=ws.cross(vs).let{x->x.x*n.x+x.y*n.y+x.z*n.z}
        val uw=us.cross(ws).let{x->x.x*n.x+x.y*n.y+x.z*n.z}
        val beta=wv/d;val gamma=uw/d
        if(!beta.isFinite()||!gamma.isFinite()||!(1-beta-gamma).isFinite())return null
        return Barycentric(1-beta-gamma,beta,gamma)
    }
    /** Closest point on the closed triangle, including its edges and degenerate cases. */
    public fun closestPoint(p:MeshPoint):MeshPoint {
        val q=barycentric(p)
        if(q!=null&&q.a>=0&&q.b>=0&&q.c>=0)return q.interpolate(a,b,c)
        fun edge(s:MeshPoint,t:MeshPoint):MeshPoint {
            val d=t-s;val n=d.norm()
            if(n==0.0)return s
            val f=((p-s).dot(d.unit())/n).coerceIn(0.0,1.0)
            return s+d*f
        }
        return listOf(edge(a,b),edge(b,c),edge(c,a)).minByOrNull{(p-it).norm()}!!
    }
}

/** Immutable indexed triangle mesh. Coordinates are packed XYZ doubles; indices are triples.
 * No welding, coordinate conversion, topology repair or unit inference. Arrays are copied.
 * Degenerate triangles are retained for diagnostics. Empty meshes have no bounds.
 */
public class TriangleMesh(vertices:DoubleArray,indices:IntArray) {
    private val xyz=vertices.copyOf()
    private val faces=indices.copyOf()
    init {
        require(xyz.size%3==0&&faces.size%3==0&&xyz.all(Double::isFinite))
        require(faces.all{it>=0&&it<xyz.size/3})
    }
    public val vertexCount:Int get()=xyz.size/3
    public val triangleCount:Int get()=faces.size/3
    public fun vertices():DoubleArray=xyz.copyOf()
    public fun indices():IntArray=faces.copyOf()
    public fun vertex(index:Int):MeshPoint {
        require(index in 0 until vertexCount);val i=index*3
        return MeshPoint(xyz[i],xyz[i+1],xyz[i+2])
    }
    public fun triangle(index:Int):MeshTriangle {
        require(index in 0 until triangleCount);val i=index*3
        return MeshTriangle(vertex(faces[i]),vertex(faces[i+1]),vertex(faces[i+2]))
    }
    /** Bounds of all stored vertices, including unused vertices. */
    public fun bounds():MeshBox? {
        if(vertexCount==0)return null
        val lo=doubleArrayOf(xyz[0],xyz[1],xyz[2]);val hi=lo.copyOf()
        for(i in xyz.indices){val k=i%3;lo[k]=min(lo[k],xyz[i]);hi[k]=max(hi[k],xyz[i])}
        return MeshBox(MeshPoint(lo[0],lo[1],lo[2]),MeshPoint(hi[0],hi[1],hi[2]))
    }
}
