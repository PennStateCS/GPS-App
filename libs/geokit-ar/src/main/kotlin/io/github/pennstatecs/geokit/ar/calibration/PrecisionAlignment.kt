package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.ar.model.ModelMove
import kotlin.math.*

/** Placement calculations in anchor-relative ENU metres. Positive renderer yaw turns east toward north.
 * A pivot is expressed relative to the CURRENT rotation origin, after normalization, pitch and roll.
 * The returned move combines rotation and compensating translation as one edit. */
public object PrecisionAlignment {
    public fun pivotTurn(deltaYawDeg:Double,pivotEastM:Double,pivotNorthM:Double):ModelMove {
        require(listOf(deltaYawDeg,pivotEastM,pivotNorthM).all{it.isFinite()})
        val a=Math.toRadians(deltaYawDeg%360.0)
        val c=cos(a);val s=sin(a)
        return checked(pivotEastM*(1-c)+pivotNorthM*s,
            pivotNorthM*(1-c)-pivotEastM*s,deltaYawDeg)
    }

    /** Result of [alignHeading]: the composed [ModelMove], the source and target baseline lengths, and
     *  the residual between their endpoints after alignment. */
    public data class HeadingResult(val move:ModelMove,val sourceLengthM:Double,val targetLengthM:Double,
        val endpointResidualM:Double)

    /** Align directed horizontal baselines (start to end), keeping the source start fixed.
     * Source start is the chosen pivot; both baselines are in the SAME ENU frame.
     * Does not translate the start to a different survey location or change scale.
     * The minimum baseline is caller-selected and must reflect observation uncertainty. */
    public fun alignHeading(sourceEastM:Double,sourceNorthM:Double,targetEastM:Double,targetNorthM:Double,
        pivotEastM:Double,pivotNorthM:Double,minBaselineM:Double):HeadingResult {
        require(listOf(sourceEastM,sourceNorthM,targetEastM,targetNorthM,minBaselineM).all{it.isFinite()})
        require(minBaselineM>0)
        val sl=hypot(sourceEastM,sourceNorthM);val tl=hypot(targetEastM,targetNorthM)
        require(sl.isFinite()&&tl.isFinite()&&sl>=minBaselineM&&tl>=minBaselineM){"Baseline is too short"}
        val e=sourceEastM/sl;val n=sourceNorthM/sl;val te=targetEastM/tl;val tn=targetNorthM/tl
        val yaw=Math.toDegrees(atan2(e*tn-n*te,e*te+n*tn))
        return HeadingResult(pivotTurn(yaw,pivotEastM,pivotNorthM),sl,tl,abs(sl-tl))
    }

    private fun checked(e:Double,n:Double,yaw:Double):ModelMove {
        val result=ModelMove(eastM=e.toFloat(),northM=n.toFloat(),yawDeg=yaw.toFloat())
        require(result.eastM.isFinite()&&result.northM.isFinite()&&result.yawDeg.isFinite())
        return result
    }
}
