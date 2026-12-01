package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.local.LocalEnu

/** Typed historical or current registration geometry in an explicitly supplied anchor ENU.
 * Residual convention is target minus transformed source. No placement or solve is performed.
 * Geographic outputs are in the anchor frame; the caller transforms to its plotting frame. */
public object RegistrationNetworkGeometry {
    /** Whether a control point is used in the fit or held back as an independent check. */
    public enum class Role { FIT, CHECK }
    /** An input control point: id, [Role], its surveyed target, and the fit residual (target minus
     *  transformed source), null if not solved. */
    public class Control(public val id:String,public val role:Role,public val target:CalibrationPoint,
        public val residual:CalibrationPoint?)
    /** An output network point: id, surveyed target, predicted position (null without a residual),
     *  spatial residual and up residual, all in the anchor frame. */
    public class Point(public val id:String,public val target:GeodeticPosition,public val predicted:GeodeticPosition?,
        public val residualM:Double?,public val upM:Double?)
    /** Built network geometry: the [Point]s, the fit-point convex hull, and the ids of check points
     *  that fall outside it. */
    public class Network(public val points:List<Point>,public val hull:List<GeodeticPosition>,
        public val outsideChecks:Set<String>?)
    public fun build(origin:LocalEnu,controls:List<Control>):Network {
        require(controls.map{it.id}.distinct().size==controls.size)
        fun position(p:CalibrationPoint)=origin.toGeodetic(p.eastM,p.northM,p.upM)
        val points=controls.map{c->
            val r=c.residual
            val predicted=r?.let{position(CalibrationPoint(c.target.eastM-it.eastM,c.target.northM-it.northM,c.target.upM-it.upM))}
            Point(c.id,position(c.target),predicted,r?.let{ControlResidual(c.id,it).spatialM},r?.upM)
        }
        val checks=controls.filter{it.role==Role.CHECK}
        val coverage=HorizontalControlCoverage.coverage(controls.filter{it.role==Role.FIT}.map{it.target},checks.map{it.target})
        val hull=coverage?.first?.map(::position).orEmpty()
        val outside=coverage?.second?.let{flags->checks.filterIndexed{i,_->flags[i]}.map{it.id}.toSet()}
        return Network(points,hull,outside)
    }
}
