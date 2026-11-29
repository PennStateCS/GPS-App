package io.github.pennstatecs.geokit.ar.model

import kotlin.math.cos
import kotlin.math.sin

/** Pure camera framing helpers. Y up; yaw zero looks from positive Z.
 * Legacy framing factors are caller choices, not guaranteed fit-to-bounds. */
public object ModelCamera {
    public fun aspectRatio(width:Int,height:Int):Double {
        require(width>0&&height>0)
        return width.toDouble()/height
    }
    public fun orbitEye(target:Vec3,distance:Float,pitchDeg:Double,yawDeg:Double):Vec3 {
        require(distance.isFinite()&&distance>0&&pitchDeg.isFinite()&&yawDeg.isFinite())
        val pitch=Math.toRadians(pitchDeg);val yaw=Math.toRadians(yawDeg)
        val cp=cos(pitch).toFloat();val sp=sin(pitch).toFloat()
        val sy=sin(yaw).toFloat();val cy=cos(yaw).toFloat()
        return Vec3(target.x+distance*cp*sy,target.y+distance*sp,target.z+distance*cp*cy)
    }
    public fun legacyDistance(halfExtent:FloatArray,factor:Float):Float {
        require(halfExtent.size>=3&&factor.isFinite()&&factor>0)
        return maxOf(halfExtent[0],halfExtent[1],halfExtent[2]).coerceAtLeast(0.01f)*factor
    }
    /** Conservative sphere fit for all orbit angles. Vertical FOV in degrees. */
    public fun fitDistance(radiusM:Double,verticalFovDeg:Double,aspect:Double,margin:Double):Double {
        require(radiusM.isFinite()&&radiusM>0&&verticalFovDeg in 0.0..179.0&&verticalFovDeg>0&&aspect.isFinite()&&aspect>0&&margin.isFinite()&&margin>=1)
        val half=Math.toRadians(verticalFovDeg/2)
        val limiting=minOf(half,kotlin.math.atan(kotlin.math.tan(half)*aspect))
        return (radiusM/sin(limiting)*margin).also{require(it.isFinite())}
    }
}
