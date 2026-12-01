package io.github.pennstatecs.geokit.ellipsoid

import io.github.pennstatecs.geokit.heading.HeadingMath

/** Stateless track decimation; callers own observation provenance, storage and point limits. */
public object TrackPointFilter {
    public class Point(public val latDeg:Double,public val lonDeg:Double,public val courseDeg:Double?)
    public fun accept(previous:Point?,current:Point,minDistanceM:Double,minCourseChangeDeg:Double):Boolean {
        require(minDistanceM.isFinite() && minDistanceM>0 && minCourseChangeDeg.isFinite() && minCourseChangeDeg>0)
        fun valid(p:Point)=p.latDeg in -90.0..90.0 && p.lonDeg in -180.0..180.0
        if(!valid(current))return false
        if(previous==null || !valid(previous))return true
        if(Geodesic.distanceM(previous.latDeg,previous.lonDeg,current.latDeg,current.lonDeg)>=minDistanceM)return true
        val a=previous.courseDeg;val b=current.courseDeg
        return a!=null && b!=null && a.isFinite() && b.isFinite() &&
            HeadingMath.angularDistanceDeg(a,b)>=minCourseChangeDeg
    }
}
