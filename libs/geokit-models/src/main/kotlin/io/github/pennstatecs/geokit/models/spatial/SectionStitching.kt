package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Ordered section polyline; closed paths repeat their initial point. */
public class SectionPolyline internal constructor(points:List<MeshPoint>,public val closed:Boolean) {
    public val points:List<MeshPoint> = java.util.Collections.unmodifiableList(ArrayList(points))
    public val length:Double get()=points.zipWithNext().sumOf{(a,b)->(b-a).norm()}.also{require(it.isFinite())}
}

/** Branch vertices are not traversed as if an unambiguous continuation exists. */
public class StitchedSection internal constructor(paths:List<SectionPolyline>,
    public val branchVertices:Int,public val duplicateSegments:Int,public val collapsedSegments:Int) {
    public val paths:List<SectionPolyline> = java.util.Collections.unmodifiableList(ArrayList(paths))
}

/** Exact or tolerance-based endpoint stitching. Tolerance uses Euclidean distance
 * to the first representative (not transitive clustering); input order breaks ties.
 * Does not infer lines through coplanar faces, or repair crossing segments.
 */
public object SectionStitching {
    public fun stitch(section:MeshSection,tolerance:Double,maxEndpoints:Int):StitchedSection {
        require(tolerance.isFinite()&&tolerance>=0&&maxEndpoints>0)
        require(section.segments.size.toLong()*2<=maxEndpoints){"Endpoint budget exceeded"}
        val points=ArrayList<MeshPoint>()
        data class Cell(val x:Long,val y:Long,val z:Long)
        val exact=HashMap<MeshPoint,Int>()
        val cells=HashMap<Cell,MutableList<Int>>()
        val origin=section.segments.firstOrNull()?.start?:return StitchedSection(emptyList(),0,0,0)
        fun cell(p:MeshPoint):Cell {
            fun c(x:Double):Long{
                val q=floor(x/tolerance)
                require(q.isFinite()&&abs(q)<4503599627370496.0){"Endpoint grid exceeds precision"}
                return q.toLong()
            }
            return Cell(c(p.x-origin.x),c(p.y-origin.y),c(p.z-origin.z))
        }
        fun id(p:MeshPoint):Int{
            if(tolerance==0.0){
                val k=MeshPoint(if(p.x==0.0)0.0 else p.x,if(p.y==0.0)0.0 else p.y,if(p.z==0.0)0.0 else p.z)
                return exact.getOrPut(k){points.add(k);points.lastIndex}
            }
            val c=cell(p);var best=Int.MAX_VALUE
            for(x in -1L..1L)for(y in -1L..1L)for(z in -1L..1L){
                for(i in cells[Cell(c.x+x,c.y+y,c.z+z)].orEmpty()){
                    if(i<best&&(points[i]-p).norm()<=tolerance)best=i
                }
            }
            if(best!=Int.MAX_VALUE)return best
            val i=points.size;points.add(p);cells.getOrPut(c){ArrayList()}.add(i);return i
        }
        data class Edge(val a:Int,val b:Int)
        val edges=ArrayList<Edge>();val keys=HashSet<Long>()
        var duplicates=0;var collapsed=0
        for(s in section.segments){
            val a=id(s.start);val b=id(s.end)
            if(a==b){collapsed++;continue}
            val key=(min(a,b).toLong() shl 32) or max(a,b).toLong()
            if(!keys.add(key)){duplicates++;continue}
            edges.add(Edge(a,b))
        }
        val adj=Array(points.size){ArrayList<Int>()}
        edges.forEachIndexed{i,e->adj[e.a].add(i);adj[e.b].add(i)}
        val visited=BooleanArray(edges.size);val paths=ArrayList<SectionPolyline>()
        fun walk(start:Int,first:Int){
            val path=ArrayList<MeshPoint>();path.add(points[start])
            var node=start;var edge=first
            while(!visited[edge]){
                visited[edge]=true
                val e=edges[edge];node=if(e.a==node)e.b else e.a
                path.add(points[node])
                if(node==start||adj[node].size!=2)break
                edge=adj[node].firstOrNull{!visited[it]}?:break
            }
            paths.add(SectionPolyline(path,node==start))
        }
        for(i in adj.indices)if(adj[i].size!=2)for(e in adj[i])if(!visited[e])walk(i,e)
        for(i in edges.indices)if(!visited[i])walk(edges[i].a,i)
        return StitchedSection(paths,adj.count{it.size>2},duplicates,collapsed)
    }
}
