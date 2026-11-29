package io.github.pennstatecs.geokit.survey

import kotlin.math.*

/** Distance and grid azimuth of a planar displacement. Coincident points have no bearing. */
public class SurveyInverse internal constructor(public val distanceM:Double,public val bearingDeg:Double?)

/** Signed shoelace area (positive counterclockwise in east/north coordinates), absolute area and perimeter.
 * Input must be a simple planar polygon; topology is not validated. No geodesic area or slope correction.
 */
public class SurveyPolygon internal constructor(public val signedAreaM2:Double,public val perimeterM:Double) {
    public val areaM2:Double get()=abs(signedAreaM2)
}

/** Slope distance resolved into horizontal distance and signed elevation change. */
public class SlopeReduction internal constructor(public val horizontalM:Double,public val riseM:Double)

/** Plane surveying in a single Cartesian metre frame. Bearings clockwise from grid north.
 * Geographic coordinates, grid/ground scale, convergence and atmospheric corrections are caller concerns.
 */
public object SurveyGeometry {
    public fun forward(start:SurveyPoint2D,distanceM:Double,bearingDeg:Double):SurveyPoint2D {
        require(distanceM.isFinite()&&distanceM>=0&&bearingDeg.isFinite())
        val a=Math.toRadians(bearingDeg%360)
        return SurveyPoint2D(start.eastM+distanceM*sin(a),start.northM+distanceM*cos(a))
    }
    public fun inverse(start:SurveyPoint2D,end:SurveyPoint2D):SurveyInverse {
        val e=end.eastM-start.eastM;val n=end.northM-start.northM
        val d=hypot(e,n)
        require(d.isFinite()){"Displacement overflow"}
        return SurveyInverse(d,if(d==0.0)null else normalize(Math.toDegrees(atan2(e,n))))
    }

    /** Reconstruct leg bearings of a closed polygon from first-leg bearing and interior angles.
     * angles[i] is at vertex i, first leg is vertex 0 -> 1. Clockwise polygon turns right
     * by 180-interiorAngle, counterclockwise turns left. Reflex angles are supported.
     * Closure is not forced; use adjusted angles if angular closure is required.
     */
    public fun reconstructBearings(firstBearingDeg:Double,interiorAnglesDeg:DoubleArray,clockwise:Boolean):DoubleArray {
        require(firstBearingDeg.isFinite())
        require(interiorAnglesDeg.size>=3&&interiorAnglesDeg.all{it.isFinite()&&it>0&&it<360})
        val result=DoubleArray(interiorAnglesDeg.size)
        result[0]=normalize(firstBearingDeg)
        for(i in 1 until result.size)
            result[i]=normalize(result[i-1]+(if(clockwise)1 else -1)*(180-interiorAnglesDeg[i]))
        return result
    }

    /** Closed polygon area/perimeter. Accepts implicit closure or one repeated closing vertex.
     * Translate to the first vertex before the shoelace sum to reduce large-grid-offset cancellation.
     */
    public fun polygon(vertices:List<SurveyPoint2D>):SurveyPolygon {
        require(vertices.size>=3)
        val o=vertices.first()
        val last=vertices.last()
        val v=if(last.eastM==o.eastM&&last.northM==o.northM)vertices.dropLast(1) else vertices
        require(v.size>=3&&v.map{it.eastM to it.northM}.toSet().size==v.size){"Expected distinct polygon vertices"}
        var twice=0.0;var correction=0.0;var perimeter=0.0
        for(i in v.indices){
            val a=v[i];val b=v[(i+1)%v.size]
            val term=(a.eastM-o.eastM)*(b.northM-o.northM)-(a.northM-o.northM)*(b.eastM-o.eastM)
            val y=term-correction;val next=twice+y;correction=(next-twice)-y;twice=next
            perimeter+=inverse(a,b).distanceM
        }
        require(twice.isFinite()&&perimeter.isFinite()){"Polygon arithmetic overflow"}
        return SurveyPolygon(twice/2,perimeter)
    }

    /** Elevation angle from horizontal, positive upward; degrees in [-90,90]. */
    public fun slopeFromElevationAngle(slopeM:Double,elevationAngleDeg:Double):SlopeReduction {
        require(slopeM.isFinite()&&slopeM>=0&&elevationAngleDeg in -90.0..90.0)
        val a=Math.toRadians(elevationAngleDeg)
        return SlopeReduction(if(abs(elevationAngleDeg)==90.0)0.0 else slopeM*cos(a),slopeM*sin(a))
    }
    /** Zenith angle measured downward from vertical, degrees in [0,180]. */
    public fun slopeFromZenithAngle(slopeM:Double,zenithAngleDeg:Double):SlopeReduction {
        require(zenithAngleDeg in 0.0..180.0)
        return slopeFromElevationAngle(slopeM,90-zenithAngleDeg)
    }
    /** Signed rise supplied independently; scaled formula avoids squaring the slope distance. */
    public fun slopeFromRise(slopeM:Double,riseM:Double):SlopeReduction {
        require(slopeM.isFinite()&&slopeM>=0&&riseM.isFinite()&&abs(riseM)<=slopeM)
        if(slopeM==0.0)return SlopeReduction(0.0,riseM)
        val ratio=abs(riseM)/slopeM
        return SlopeReduction(slopeM*sqrt((1-ratio)*(1+ratio)),riseM)
    }
    private fun normalize(deg:Double):Double {
        val d=deg%360
        // A tiny negative remainder plus 360 rounds to exactly 360.0, outside [0, 360).
        val r=if(d<0)d+360 else d
        return if(r>=360.0||r==0.0)0.0 else r
    }
}
