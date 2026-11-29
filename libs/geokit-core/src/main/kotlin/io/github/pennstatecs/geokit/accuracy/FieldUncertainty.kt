package io.github.pennstatecs.geokit.accuracy

import kotlin.math.*

/** First-order survey pole error model. All lengths in metres, angles in degrees.
 * Independent uncertainties in axial length, tilt from vertical, and clockwise azimuth from north.
 * Assumes a straight pole and a known mean orientation; does not model bending or receiver firmware.
 */
public object PoleUncertainty {
    /** Independent pole and phase-center length errors, combined as a standard deviation. */
    public fun antennaHeightSigmaM(poleSigmaM:Double,phaseCenterSigmaM:Double):Double {
        require(poleSigmaM.isFinite()&&poleSigmaM>=0&&phaseCenterSigmaM.isFinite()&&phaseCenterSigmaM>=0)
        return hypot(poleSigmaM,phaseCenterSigmaM).also{require(it.isFinite())}
    }

    /** Covariance of the antenna-to-mark correction in ENU.
     * At zero tilt the azimuth derivative vanishes; use verticalPole for independent two-axis tilt errors.
     * All sigmas are one standard deviation, not confidence radii.
     */
    public fun tiltedPole(lengthM:Double,tiltDeg:Double,azimuthDeg:Double,lengthSigmaM:Double,
        tiltSigmaDeg:Double,azimuthSigmaDeg:Double):CartesianCovariance {
        require(lengthM.isFinite()&&lengthM>=0&&tiltDeg in 0.0..90.0&&azimuthDeg.isFinite())
        require(listOf(lengthSigmaM,tiltSigmaDeg,azimuthSigmaDeg).all{it.isFinite()&&it>=0})
        val t=Math.toRadians(tiltDeg);val a=Math.toRadians(azimuthDeg%360)
        val st=sin(t);val ct=cos(t);val sa=sin(a);val ca=cos(a)
        val j=doubleArrayOf(st*sa,lengthM*ct*sa,lengthM*st*ca,
            st*ca,lengthM*ct*ca,-lengthM*st*sa,ct,-lengthM*st,0.0)
        fun square(x:Double)=x*x
        return CartesianCovariance(square(lengthSigmaM),square(Math.toRadians(tiltSigmaDeg)),
            square(Math.toRadians(azimuthSigmaDeg)),0.0,0.0,0.0).transform(j)
    }

    /** Upright pole: independent small east/north angular errors (degrees) and axial length error. */
    public fun verticalPole(lengthM:Double,lengthSigmaM:Double,eastTiltSigmaDeg:Double,northTiltSigmaDeg:Double):CartesianCovariance {
        require(listOf(lengthM,lengthSigmaM,eastTiltSigmaDeg,northTiltSigmaDeg).all{it.isFinite()&&it>=0})
        val e=lengthM*Math.toRadians(eastTiltSigmaDeg);val n=lengthM*Math.toRadians(northTiltSigmaDeg)
        return CartesianCovariance(e*e,n*n,lengthSigmaM*lengthSigmaM,0.0,0.0,0.0)
    }
}

/** First-order local horizontal distance/bearing uncertainty; bearing is clockwise from north.
 * At coincidence both linearized statistics are undefined. Near coincidence bearing can be unreliable.
 */
public class StakeoutUncertainty internal constructor(
    public val distanceM:Double,public val bearingDeg:Double?,
    public val distanceSigmaM:Double?,public val bearingSigmaDeg:Double?,
    public val linearizationReliable:Boolean
)

/** Local planar stakeout, not an ellipsoidal geodesic. Inputs and covariance share one ENU frame. */
public object StakeoutErrorPropagation {
    /** Delta target minus observer, covariance of that difference (including correlation if known).
     * Reliability flag uses a caller-selected distance / largest horizontal sigma threshold.
     */
    public fun local(eastM:Double,northM:Double,covariance:HorizontalCovariance,minDistanceToSigma:Double=5.0):StakeoutUncertainty {
        require(eastM.isFinite()&&northM.isFinite()&&minDistanceToSigma.isFinite()&&minDistanceToSigma>0)
        val d=hypot(eastM,northM);require(d.isFinite())
        if(d==0.0)return StakeoutUncertainty(0.0,null,null,null,false)
        val e=eastM/d;val n=northM/d
        val c=CartesianCovariance(covariance.eastVarianceM2,covariance.northVarianceM2,0.0,covariance.eastNorthCovarianceM2,0.0,0.0)
        val r=c.transform(doubleArrayOf(e,n,0.0,n,-e,0.0,0.0,0.0,1.0))
        val maxSigma=covariance.confidenceEllipse(1-exp(-0.5)).semiMajorM
        val sigmaDeg=Math.toDegrees(sqrt(r.yy)/d)
        return StakeoutUncertainty(d,(Math.toDegrees(atan2(e,n))+360)%360,sqrt(r.xx),
            sigmaDeg.takeIf{it.isFinite()},d/maxSigma>=minDistanceToSigma)
    }
}
