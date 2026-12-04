package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Immutable median-partitioned triangle bounding volume hierarchy.
 * Builds once from an immutable mesh; queries are thread-safe and preserve original
 * triangle indices. Exact-distance ties prefer the lowest index, as in MeshQueries.
 * No rendering or app placement is involved. Memory is O(triangle count).
 */
public class MeshSpatialIndex(mesh:TriangleMesh,leafSize:Int) {
    /** The mesh this index was built from. Immutable, so the index can never go stale; queries that need triangle
     * geometry should take it from here rather than accept a separately supplied mesh. */
    public val mesh:TriangleMesh=mesh
    init { require(leafSize in 1..256) }
    private val order=IntArray(mesh.triangleCount){it}
    private class Node(val box:MeshBox,val start:Int,val end:Int,val left:Node?,val right:Node?)
    // Scratch belongs only to construction; no per-comparison triangle allocations.
    private val root:Node?=if(order.isEmpty())null else {
        val geometry=DoubleArray(Math.multiplyExact(order.size,9))
        for(i in order.indices){
            val t=mesh.triangle(i)
            val a=t.a;val b=t.b;val c=t.c;val k=i*9
            geometry[k]=minOf(a.x,b.x,c.x);geometry[k+1]=minOf(a.y,b.y,c.y);geometry[k+2]=minOf(a.z,b.z,c.z)
            geometry[k+3]=maxOf(a.x,b.x,c.x);geometry[k+4]=maxOf(a.y,b.y,c.y);geometry[k+5]=maxOf(a.z,b.z,c.z)
            geometry[k+6]=a.x/3+b.x/3+c.x/3;geometry[k+7]=a.y/3+b.y/3+c.y/3;geometry[k+8]=a.z/3+b.z/3+c.z/3
        }
        build(0,order.size,leafSize,geometry)
    }
    private fun build(start:Int,end:Int,leaf:Int,geometry:DoubleArray):Node {
        var lx=Double.POSITIVE_INFINITY;var ly=lx;var lz=lx
        var hx=Double.NEGATIVE_INFINITY;var hy=hx;var hz=hx
        for(i in start until end){
            val k=order[i]*9
            lx=min(lx,geometry[k]);ly=min(ly,geometry[k+1]);lz=min(lz,geometry[k+2])
            hx=max(hx,geometry[k+3]);hy=max(hy,geometry[k+4]);hz=max(hz,geometry[k+5])
        }
        val box=MeshBox(MeshPoint(lx,ly,lz),MeshPoint(hx,hy,hz))
        if(end-start<=leaf)return Node(box,start,end,null,null)
        val s=box.size()
        val axis=if(s.x>=s.y&&s.x>=s.z)0 else if(s.y>=s.z)1 else 2
        val mid=start+(end-start)/2
        // Partition in place; bounded iterations even when all centroids coincide.
        fun key(i:Int):Double = geometry[i*9+6+axis]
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
        return Node(box,start,end,build(start,mid,leaf,geometry),build(mid,end,leaf,geometry))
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

    /** Best-first single nearest search (binary heap of nodes by box lower bound). Same results as [nearestPoint];
     * measured 5–15 % slower than the ordered depth-first search for a single nearest point (see the Phase 3–6 report),
     * so it is kept only as a reference for tests and benchmarks.
     */
    internal fun nearestPointBestFirst(point:MeshPoint,maxDistance:Double):NearestMeshPoint? {
        require(!maxDistance.isNaN()&&maxDistance>=0)
        val start=root?:return null
        var best:NearestMeshPoint?=null;var limit=maxDistance
        val pointMagnitude=maxOf(abs(point.x),abs(point.y),abs(point.z))
        fun lower(b:MeshBox):Double {
            fun gap(v:Double,lo:Double,hi:Double)=when{v<lo->lo-v;v>hi->v-hi;else->0.0}
            return hypot(hypot(gap(point.x,b.min.x,b.max.x),gap(point.y,b.min.y,b.max.y)),gap(point.z,b.min.z,b.max.z))
        }
        fun slack(b:MeshBox):Double {
            val mag=maxOf(maxOf(abs(b.min.x),abs(b.min.y),abs(b.min.z)),maxOf(abs(b.max.x),abs(b.max.y),abs(b.max.z)))
            val ext=b.size().let{maxOf(it.x,it.y,it.z)}
            return 4*MeshQueries.HIT_TOLERANCE*(mag+ext+pointMagnitude+limit)
        }
        // Every node's box lies inside the root's, so the root's slack bounds every node's: once the smallest key
        // exceeds limit by more than that, no remaining node can pass its own test and the search is complete.
        val heap=NodeHeap()
        heap.push(start,lower(start.box))
        while(heap.size>0){
            val key=heap.peekKey();val n=heap.pop()
            if(key-limit>slack(start.box))break
            if(key-limit>slack(n.box))continue
            val l=n.left;val r=n.right
            if(l==null||r==null){
                for(i in n.start until n.end){
                    val id=order[i];val p=mesh.triangle(id).closestPoint(point);val d=(p-point).norm()
                    val old=best
                    if(d<=limit&&(old==null||d<limit||id<old.triangleIndex)){
                        best=NearestMeshPoint(id,p,d);limit=d
                    }
                }
            }else{
                val kl=lower(l.box);val kr=lower(r.box)
                if(kl-limit<=slack(l.box))heap.push(l,kl)
                if(kr-limit<=slack(r.box))heap.push(r,kr)
            }
        }
        return best
    }

    /**
     * The [k] closest triangles within [maxDistance], nearest first (ties by lowest triangle index), each with its
     * closest point. Best-first over the hierarchy: nodes are expanded in order of their box lower bound and the search
     * stops when the nearest unexpanded box is farther than the current k-th distance (plus the same rounding slack as
     * [nearestPoint]). Equal to sorting every triangle by distance and taking the first k; see
     * MeshSpatialIndexBestFirstTest.
     */
    public fun nearestPoints(point:MeshPoint,k:Int,maxDistance:Double):List<NearestMeshPoint> {
        require(k in 1..1_000_000&&!maxDistance.isNaN()&&maxDistance>=0)
        val start=root?:return emptyList()
        val pointMagnitude=maxOf(abs(point.x),abs(point.y),abs(point.z))
        // Max-heap of the best k so far: worst (largest distance, then largest index) at the top.
        val best=java.util.PriorityQueue<NearestMeshPoint>(k+1,compareByDescending<NearestMeshPoint>{it.distance}.thenByDescending{it.triangleIndex})
        fun limit()=if(best.size<k)maxDistance else best.peek().distance
        fun lower(b:MeshBox):Double {
            fun gap(v:Double,lo:Double,hi:Double)=when{v<lo->lo-v;v>hi->v-hi;else->0.0}
            return hypot(hypot(gap(point.x,b.min.x,b.max.x),gap(point.y,b.min.y,b.max.y)),gap(point.z,b.min.z,b.max.z))
        }
        fun slack(b:MeshBox,lim:Double):Double {
            val mag=maxOf(maxOf(abs(b.min.x),abs(b.min.y),abs(b.min.z)),maxOf(abs(b.max.x),abs(b.max.y),abs(b.max.z)))
            val ext=b.size().let{maxOf(it.x,it.y,it.z)}
            return 4*MeshQueries.HIT_TOLERANCE*(mag+ext+pointMagnitude+lim)
        }
        val heap=NodeHeap()
        heap.push(start,lower(start.box))
        while(heap.size>0){
            val key=heap.peekKey();val n=heap.pop();val lim=limit()
            if(key-lim>slack(start.box,lim))break
            if(key-lim>slack(n.box,lim))continue
            val l=n.left;val r=n.right
            if(l==null||r==null){
                for(i in n.start until n.end){
                    val id=order[i];val p=mesh.triangle(id).closestPoint(point);val d=(p-point).norm()
                    if(d>maxDistance)continue
                    if(best.size<k){best.add(NearestMeshPoint(id,p,d));continue}
                    val w=best.peek()
                    if(d<w.distance||(d==w.distance&&id<w.triangleIndex)){best.poll();best.add(NearestMeshPoint(id,p,d))}
                }
            }else{
                heap.push(l,lower(l.box));heap.push(r,lower(r.box))
            }
        }
        return best.sortedWith(compareBy<NearestMeshPoint>{it.distance}.thenBy{it.triangleIndex})
    }

    /** Binary min-heap of nodes by lower-bound distance; ties by insertion order are irrelevant to the result. */
    private class NodeHeap {
        private var keys=DoubleArray(64);private var nodes=arrayOfNulls<Node>(64);var size=0
        fun push(n:Node,k:Double){
            if(size==keys.size){keys=keys.copyOf(size*2);nodes=nodes.copyOf(size*2)}
            var i=size++;keys[i]=k;nodes[i]=n
            while(i>0){val p=(i-1)/2;if(keys[p]<=keys[i])break;swap(i,p);i=p}
        }
        fun peekKey():Double=keys[0]
        fun pop():Node{
            val top=nodes[0]!!;size--
            keys[0]=keys[size];nodes[0]=nodes[size];nodes[size]=null
            var i=0
            while(true){
                val a=2*i+1;val b=a+1;var m=i
                if(a<size&&keys[a]<keys[m])m=a
                if(b<size&&keys[b]<keys[m])m=b
                if(m==i)break;swap(i,m);i=m
            }
            return top
        }
        private fun swap(i:Int,j:Int){val k=keys[i];keys[i]=keys[j];keys[j]=k;val n=nodes[i];nodes[i]=nodes[j];nodes[j]=n}
    }

    /** Closest surface point, including degenerate triangles. Depth-first, children ordered by box lower bound, with
     * conservative pruning. */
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
