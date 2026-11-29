package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Immutable median-partitioned triangle bounding volume hierarchy.
 * Builds once from an immutable mesh; queries are thread-safe and preserve original
 * triangle indices. Exact-distance ties prefer the lowest index, as in MeshQueries.
 * No rendering or app placement is involved. Memory is O(triangle count).
 */
public class MeshSpatialIndex(private val mesh:TriangleMesh,leafSize:Int) {
    init { require(leafSize in 1..256) }
    private val order=IntArray(mesh.triangleCount){it}
    private class Node(val box:MeshBox,val start:Int,val end:Int,val left:Node?,val right:Node?)
    private val root:Node?=if(order.isEmpty())null else build(0,order.size,leafSize)
    private fun coordinate(p:MeshPoint,axis:Int)=when(axis){0->p.x;1->p.y;else->p.z}
    private fun build(start:Int,end:Int,leaf:Int):Node {
        var lx=Double.POSITIVE_INFINITY;var ly=lx;var lz=lx
        var hx=Double.NEGATIVE_INFINITY;var hy=hx;var hz=hx
        for(i in start until end){
            val t=mesh.triangle(order[i])
            for(p in listOf(t.a,t.b,t.c)){
                lx=min(lx,p.x);ly=min(ly,p.y);lz=min(lz,p.z)
                hx=max(hx,p.x);hy=max(hy,p.y);hz=max(hz,p.z)
            }
        }
        val box=MeshBox(MeshPoint(lx,ly,lz),MeshPoint(hx,hy,hz))
        if(end-start<=leaf)return Node(box,start,end,null,null)
        val s=box.size()
        val axis=if(s.x>=s.y&&s.x>=s.z)0 else if(s.y>=s.z)1 else 2
        val mid=start+(end-start)/2
        // Partition in place; bounded iterations even when all centroids coincide.
        fun key(i:Int):Double {
            val t=mesh.triangle(i)
            return coordinate(t.a,axis)/3+coordinate(t.b,axis)/3+coordinate(t.c,axis)/3
        }
        var lo=start;var hi=end-1
        // Median quickselect with a bounded fallback to a balanced arbitrary partition.
        // Poor split quality changes performance, not the result of a query.
        repeat(64){
            if(lo>=hi)return@repeat
            val pivot=key(order[lo+(hi-lo)/2])
            var i=lo;var j=hi
            while(i<=j){
                while(i<=hi&&key(order[i])<pivot)i++
                while(j>=lo&&key(order[j])>pivot)j--
                if(i<=j){val a=order[i];order[i]=order[j];order[j]=a;i++;j--}
            }
            if(mid<=j)hi=j else if(mid>=i)lo=i else {lo=mid;hi=mid}
        }
        return Node(box,start,end,build(start,mid,leaf),build(mid,end,leaf))
    }

    /** Nearest forward ray hit. Distance limit is inclusive; infinity means unbounded. */
    public fun firstHit(ray:MeshRay,maxDistance:Double):MeshHit? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        var best:MeshHit?=null;var limit=maxDistance
        fun visit(n:Node){
            if(!MeshQueries.overlapsPadded(ray,n.box,limit))return
            val l=n.left;val r=n.right
            if(l==null||r==null){
                for(i in n.start until n.end){
                    val id=order[i]
                    val h=MeshQueries.intersectTriangle(ray,mesh.triangle(id),limit)?:continue
                    val old=best
                    if(old==null||h.distance<limit||h.distance==limit&&id<old.triangleIndex){
                        best=MeshHit(id,h);limit=h.distance
                    }
                }
            }else{
                // Visit order only affects speed; culling inside visit is conservative.
                val a=MeshQueries.boxEntry(ray,l.box,limit)?:Double.POSITIVE_INFINITY
                val b=MeshQueries.boxEntry(ray,r.box,limit)?:Double.POSITIVE_INFINITY
                if(a<=b){visit(l);visit(r)}else{visit(r);visit(l)}
            }
        }
        root?.let{visit(it)};return best
    }
    /** Every forward triangle hit, sorted by distance then triangle index. Shared
     * edges may produce multiple hits; no welding or surface classification is implied.
     * A caller-supplied hit budget fails closed instead of silently truncating.
     */
    public fun allHits(ray:MeshRay,maxDistance:Double,maxHits:Int):List<MeshHit> {
        require(!maxDistance.isNaN()&&maxDistance>=0&&maxHits>0)
        val hits=ArrayList<MeshHit>()
        fun visit(n:Node){
            if(!MeshQueries.overlapsPadded(ray,n.box,maxDistance))return
            val l=n.left;val r=n.right
            if(l==null||r==null){
                for(i in n.start until n.end){
                    val id=order[i]
                    val h=MeshQueries.intersectTriangle(ray,mesh.triangle(id),maxDistance)?:continue
                    require(hits.size<maxHits){"Ray hit budget exceeded"}
                    hits.add(MeshHit(id,h))
                }
            }else{visit(l);visit(r)}
        }
        root?.let{visit(it)}
        hits.sortWith(compareBy<MeshHit>{it.hit.distance}.thenBy{it.triangleIndex})
        return java.util.Collections.unmodifiableList(hits)
    }

    /** Closest surface point, including degenerate triangles. */
    public fun nearestPoint(point:MeshPoint,maxDistance:Double):NearestMeshPoint? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        var best:NearestMeshPoint?=null;var limit=maxDistance
        fun lower(b:MeshBox):Double {
            fun gap(v:Double,lo:Double,hi:Double)=when{v<lo->lo-v;v>hi->v-hi;else->0.0}
            return hypot(hypot(gap(point.x,b.min.x,b.max.x),gap(point.y,b.min.y,b.max.y)),gap(point.z,b.min.z,b.max.z))
        }
        val pointMagnitude=maxOf(abs(point.x),abs(point.y),abs(point.z))
        // Conservative pruning: a rounding-level slack keeps exact-distance ties on box faces.
        fun pruned(b:MeshBox):Boolean {
            val mag=maxOf(maxOf(abs(b.min.x),abs(b.min.y),abs(b.min.z)),maxOf(abs(b.max.x),abs(b.max.y),abs(b.max.z)))
            val ext=b.size().let{maxOf(it.x,it.y,it.z)}
            return lower(b)-limit>4*MeshQueries.HIT_TOLERANCE*(mag+ext+pointMagnitude+limit)
        }
        fun visit(n:Node){
            if(pruned(n.box))return
            val l=n.left;val r=n.right
            if(l==null||r==null){
                for(i in n.start until n.end){
                    val id=order[i];val p=mesh.triangle(id).closestPoint(point);val d=(p-point).norm()
                    val old=best
                    if(d<=limit&&(old==null||d<limit||id<old.triangleIndex)){
                        best=NearestMeshPoint(id,p,d);limit=d
                    }
                }
            }else if(lower(l.box)<=lower(r.box)){visit(l);visit(r)}else{visit(r);visit(l)}
        }
        root?.let{visit(it)};return best
    }
}
