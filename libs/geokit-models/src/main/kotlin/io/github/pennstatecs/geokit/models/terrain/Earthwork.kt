package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import kotlin.math.*

/** Triangle-integrated vertical differences against a horizontal reference.
 * Positive volumes are above (cut) and below (fill) the reference respectively.
 * Areas are projected XY areas, counted per triangle, NOT a union footprint.
 */
public class PlaneEarthwork internal constructor(public val referenceElevationM:Double,
    public val cutM3:Double,public val fillM3:Double,public val cutAreaM2:Double,
    public val fillAreaM2:Double,public val levelAreaM2:Double) {
    public val netM3:Double get()=cutM3-fillM3
    public val projectedAreaM2:Double get()=cutAreaM2+fillAreaM2+levelAreaM2
}

/** Exact integration of piecewise planar triangle heights in ENU metres.
 * Requires a caller-verified single-valued terrain over its intended footprint.
 * Overlaps, duplicated triangles, gaps and vertical walls are NOT checked or repaired.
 * Not a solid volume, polygon boundary clip, or certified stockpile measurement.
 */
public object Earthwork {
    public fun againstElevation(mesh:TriangleMesh,referenceElevationM:Double):PlaneEarthwork {
        require(referenceElevationM.isFinite())
        val plane=MeshPlane(MeshPoint(0.0,0.0,referenceElevationM),MeshPoint(0.0,0.0,1.0))
        class Sum {
            var value=0.0;var correction=0.0
            fun add(x:Double){require(x.isFinite()&&x>=0);val y=x-correction;val s=value+y;correction=(s-value)-y;value=s;require(s.isFinite())}
        }
        val cut=Sum();val fill=Sum();val ca=Sum();val fa=Sum();val level=Sum()
        fun projected(a:MeshPoint,b:MeshPoint,c:MeshPoint):Double {
            val u=b-a;val v=c-a
            return (abs(u.x*v.y-u.y*v.x)*0.5).also{require(it.isFinite())}
        }
        fun integrate(poly:List<MeshPoint>,positive:Boolean,area:Sum,volume:Sum){
            if(poly.size<3)return
            val a=poly.first()
            fun h(p:MeshPoint)=max(0.0,(p.z-referenceElevationM)*(if(positive)1.0 else -1.0))
            for(i in 1 until poly.lastIndex){
                val b=poly[i];val c=poly[i+1];val footprint=projected(a,b,c)
                area.add(footprint)
                volume.add(footprint*(h(a)/3+h(b)/3+h(c)/3))
            }
        }
        for(i in 0 until mesh.triangleCount){
            val t=mesh.triangle(i)
            if(t.a.z==referenceElevationM&&t.b.z==referenceElevationM&&t.c.z==referenceElevationM){
                level.add(projected(t.a,t.b,t.c));continue
            }
            integrate(TriangleClipping.clip(t,plane,true),true,ca,cut)
            integrate(TriangleClipping.clip(t,plane,false),false,fa,fill)
        }
        return PlaneEarthwork(referenceElevationM,cut.value,fill.value,ca.value,fa.value,level.value).also{
            require(it.projectedAreaM2.isFinite())
        }
    }
}
