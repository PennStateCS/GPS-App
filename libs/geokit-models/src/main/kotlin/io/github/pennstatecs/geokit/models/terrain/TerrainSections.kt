package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import kotlin.math.*

/** Exact triangle-plane section segments at a specified ENU elevation.
 * Coplanar patches are reported but not filled; lines are not stitched into polylines.
 */
public class ElevationContour internal constructor(public val elevationM:Double,public val section:MeshSection)

/** A cross-section clipped to the finite horizontal baseline.
 * Segment endpoints are station/elevation pairs in metres, not mesh XYZ.
 */
public class TerrainSectionSegment internal constructor(public val triangleIndex:Int,
    public val startStationM:Double,public val startElevationM:Double,
    public val endStationM:Double,public val endElevationM:Double)

/** A terrain cross-section result: the total section length, the retained [TerrainSectionSegment]s,
 *  and counts of coplanar triangles and single-point touches that were not turned into segments. */
public class TerrainCrossSection internal constructor(public val lengthM:Double,
    segments:List<TerrainSectionSegment>,public val coplanarTriangles:Int,public val pointTouches:Int) {
    public val segments:List<TerrainSectionSegment> = java.util.Collections.unmodifiableList(ArrayList(segments))
}

/** Explicit ENU metre terrain sections. Multiple stacked surfaces remain distinct. */
public object TerrainSections {
    public fun contour(mesh:TriangleMesh,elevationM:Double,toleranceM:Double,maxSegments:Int):ElevationContour {
        val plane=MeshPlane(MeshPoint(0.0,0.0,elevationM),MeshPoint(0.0,0.0,1.0))
        return ElevationContour(elevationM,MeshSections.intersect(mesh,plane,toleranceM,maxSegments))
    }

    /** Explicit levels, increasing and unique; total output bounded across levels.
     * Complexity is linear in triangle count per level.
     */
    public fun contours(mesh:TriangleMesh,levelsM:DoubleArray,toleranceM:Double,maxSegments:Int):List<ElevationContour> {
        require(levelsM.size<=10_000&&levelsM.all(Double::isFinite))
        require(levelsM.indices.drop(1).all{levelsM[it]>levelsM[it-1]})
        require(toleranceM.isFinite()&&toleranceM>=0&&maxSegments>0)
        val out=ArrayList<ElevationContour>();var used=0
        for(level in levelsM){
            val c=contour(mesh,level,toleranceM,maxOf(1,maxSegments-used))
            require(c.section.segments.size<=maxSegments-used){"Contour segment budget exceeded"}
            used+=c.section.segments.size;out.add(c)
        }
        return java.util.Collections.unmodifiableList(out)
    }

    /** Vertical plane along a finite horizontal baseline; segments are clipped to
     * stations [0,length]. Coplanar face/touch counts describe the entire plane.
     * Gaps, overhangs, repeated edges and vertical segments are preserved.
     */
    public fun crossSection(mesh:TriangleMesh,startEastM:Double,startNorthM:Double,
        endEastM:Double,endNorthM:Double,toleranceM:Double,maxSegments:Int):TerrainCrossSection {
        require(listOf(startEastM,startNorthM,endEastM,endNorthM).all(Double::isFinite))
        val de=endEastM-startEastM;val dn=endNorthM-startNorthM
        val length=hypot(de,dn);require(length.isFinite()&&length>0)
        val ue=de/length;val un=dn/length
        val plane=MeshPlane(MeshPoint(startEastM,startNorthM,0.0),MeshPoint(-un,ue,0.0))
        val raw=MeshSections.intersect(mesh,plane,toleranceM,maxSegments)
        val out=ArrayList<TerrainSectionSegment>()
        fun station(p:MeshPoint):Double=((p.x-startEastM)*ue+(p.y-startNorthM)*un).also{require(it.isFinite())}
        for(seg in raw.segments){
            var a=station(seg.start);var b=station(seg.end)
            var za=seg.start.z;var zb=seg.end.z
            if(a>b){val tmp=a;a=b;b=tmp;val z=za;za=zb;zb=z}
            if(b<0||a>length)continue
            if(a==b){
                if(a in 0.0..length&&za!=zb)out.add(TerrainSectionSegment(seg.triangleIndex,a,za,b,zb))
                continue
            }
            val lo=max(0.0,a);val hi=min(length,b)
            if(hi<=lo)continue
            fun z(s:Double):Double {
                val f=(s-a)/(b-a)
                return za*(1-f)+zb*f
            }
            out.add(TerrainSectionSegment(seg.triangleIndex,lo,z(lo),hi,z(hi)))
        }
        out.sortWith(compareBy<TerrainSectionSegment>{it.startStationM}.thenBy{it.endStationM}.thenBy{it.triangleIndex})
        return TerrainCrossSection(length,out,raw.coplanarTriangles,raw.pointTouches)
    }
}
