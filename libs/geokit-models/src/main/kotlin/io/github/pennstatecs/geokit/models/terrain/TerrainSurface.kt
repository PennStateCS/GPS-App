package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import kotlin.math.*

/** All terrain APIs use an explicit right-handed ENU metre frame: X east, Y north, Z up.
 * glTF Y-up scene geometry must be transformed by the caller before use.
 */
public class TerrainSurface(private val mesh:TriangleMesh,leafSize:Int) {
    private val index=MeshSpatialIndex(mesh,leafSize)
    private val box=mesh.bounds()

    /** All vertically intersected faces from top to bottom. Shared edges can produce
     * duplicate heights; vertical faces do not define an elevation. No interpolation
     * beyond the actual triangles, and no automatic choice of ground versus roof.
     */
    public fun intersections(eastM:Double,northM:Double,maxHits:Int):List<SurfaceSample> {
        require(eastM.isFinite()&&northM.isFinite()&&maxHits>0)
        val b=box?:return emptyList()
        if(eastM<b.min.x||eastM>b.max.x||northM<b.min.y||northM>b.max.y)return emptyList()
        val ray=MeshRay(MeshPoint(eastM,northM,b.max.z),MeshPoint(0.0,0.0,-1.0))
        val hits=index.allHits(ray,Double.POSITIVE_INFINITY,maxHits)
        return java.util.Collections.unmodifiableList(hits.map{sample(it)})
    }

    /** Highest or lowest intersected surface. Null when the vertical ray misses.
     * Exact height ties select the lowest triangle index.
     */
    public fun elevation(eastM:Double,northM:Double,highest:Boolean):SurfaceSample? {
        require(eastM.isFinite()&&northM.isFinite())
        val b=box?:return null
        if(eastM<b.min.x||eastM>b.max.x||northM<b.min.y||northM>b.max.y)return null
        val ray=MeshRay(MeshPoint(eastM,northM,if(highest)b.max.z else b.min.z),
            MeshPoint(0.0,0.0,if(highest)-1.0 else 1.0))
        return index.firstHit(ray,Double.POSITIVE_INFINITY)?.let{sample(it)}
    }

    /**
     * The height at (east, north) with ambiguity made explicit: hits within [mergeToleranceM] of each other (a shared
     * edge or vertex hit twice) are one height; distinct heights give [TerrainElevation.Multiple] rather than a guess.
     * At most [maxHits] raw face hits are accepted (shared edges count once per face); beyond that the result is
     * [TerrainElevation.HitLimitExceeded], never a truncated list.
     */
    public fun elevationAt(eastM:Double,northM:Double,mergeToleranceM:Double=1e-6,maxHits:Int=256):TerrainElevation {
        require(eastM.isFinite()&&northM.isFinite()&&mergeToleranceM.isFinite()&&mergeToleranceM>=0&&maxHits>0)
        // Arguments are valid, so the only IllegalArgumentException the index can raise here is its hit budget.
        val hits=try{intersections(eastM,northM,maxHits)}catch(e:IllegalArgumentException){return TerrainElevation.HitLimitExceeded(maxHits)}
        if(hits.isEmpty())return TerrainElevation.Outside
        val distinct=ArrayList<SurfaceSample>()
        for(h in hits.sortedByDescending{it.elevationM})
            if(distinct.isEmpty()||distinct.last().elevationM-h.elevationM>mergeToleranceM)distinct.add(h)
        return if(distinct.size==1)TerrainElevation.Single(distinct[0]) else TerrainElevation.Multiple(distinct)
    }

    /** Uniformly sampled profile including both endpoints. Missing surface samples remain
     * null; this is sampling, not an exact mesh/plane cross-section.
     */
    public fun profile(startEastM:Double,startNorthM:Double,endEastM:Double,endNorthM:Double,
        sampleCount:Int,highest:Boolean):List<ProfileSample> {
        require(listOf(startEastM,startNorthM,endEastM,endNorthM).all(Double::isFinite))
        require(sampleCount in 2..1_000_000)
        val de=endEastM-startEastM;val dn=endNorthM-startNorthM
        val length=hypot(de,dn);require(length.isFinite()&&length>0)
        return java.util.Collections.unmodifiableList(List(sampleCount){i->
            val f=i.toDouble()/(sampleCount-1)
            val e=if(i==sampleCount-1)endEastM else startEastM+de*f
            val n=if(i==sampleCount-1)endNorthM else startNorthM+dn*f
            ProfileSample(length*f,e,n,elevation(e,n,highest))
        })
    }

    private fun sample(h:MeshHit):SurfaceSample {
        val normal=requireNotNull(mesh.triangle(h.triangleIndex).normal())
        val up=if(normal.z<0)normal*(-1.0) else normal
        val horizontal=hypot(up.x,up.y)
        val slope=Math.toDegrees(atan2(horizontal,up.z))
        // The upward normal's horizontal component points downhill.
        val aspect=if(horizontal==0.0||up.z==0.0)null else
            (Math.toDegrees(atan2(up.x,up.y))+360)%360
        return SurfaceSample(h.triangleIndex,h.hit.point,slope,aspect)
    }
}

/** Face slope in degrees above horizontal; downhill aspect clockwise from north,
 * null for a horizontal or vertical face. No interpolated shading normals.
 */
public class SurfaceSample internal constructor(public val triangleIndex:Int,public val point:MeshPoint,
    public val slopeDeg:Double,public val downhillAspectDeg:Double?) {
    public val elevationM:Double get()=point.z
}

/** One sample along a terrain profile: the station distance and its east/north position, with the
 *  sampled [SurfaceSample] (null where the profile line misses the surface). */
public class ProfileSample internal constructor(public val stationM:Double,public val eastM:Double,
    public val northM:Double,public val surface:SurfaceSample?)

/** Triangle-wise horizontal projected area, not the union footprint.
 * Overlapping faces and stacked surfaces are counted independently.
 */
public object TerrainMeasurements {
    public fun projectedAreaM2(mesh:TriangleMesh):Double {
        var sum=0.0;var correction=0.0
        for(i in 0 until mesh.triangleCount){
            val t=mesh.triangle(i);val a=t.b-t.a;val b=t.c-t.a
            val term=abs(a.x*b.y-a.y*b.x)*0.5
            require(term.isFinite())
            val y=term-correction;val next=sum+y;correction=(next-sum)-y;sum=next
        }
        require(sum.isFinite());return sum
    }
}
