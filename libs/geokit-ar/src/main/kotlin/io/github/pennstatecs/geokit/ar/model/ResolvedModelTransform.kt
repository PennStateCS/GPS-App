package io.github.pennstatecs.geokit.ar.model

/** The anchor-local placement used by the renderer, including global scale.
 * Uses the existing float renderer operations, not a geographic transformation. */
public class ResolvedModelTransform(public val bounds:ModelBounds,public val placement:ModelPlacement,
    public val globalScale:Float,public val maxHalfExtent:Float) {
    public constructor(bounds:ModelBounds,placement:ModelPlacement,globalScale:Float):this(bounds,placement,globalScale,maxOf(bounds.size.x,bounds.size.y,bounds.size.z)/2f)
    public val normalizationScale:Float=ModelTransform.normalizationScale(maxHalfExtent)
    public val effectiveScale:Float=normalizationScale*placement.scale*globalScale
    private val offsets=bounds.resolveOffsets(placement.placementOrigin,
        Vec3(placement.originOffsetXM,placement.originOffsetYM,placement.originOffsetZM),placement.verticalOffsetM)
    public val anchorPoint:Vec3 get()=offsets.anchorPoint
    public val nudge:Vec3=ModelTransform.nudge(offsets,placement)
    public fun correctionMatrix():FloatArray=ModelTransform.compose(
        ModelCorrectionMatrix.base(effectiveScale,anchorPoint.x,anchorPoint.y,anchorPoint.z),
        placement.yawDeg,placement.pitchDeg,placement.rollDeg,nudge.x,nudge.y,nudge.z)
    public fun toAnchor(local:Vec3):Vec3 {
        val p=ModelCorrectionMatrix.transformPoint(correctionMatrix(),local.x,local.y,local.z)
        return Vec3(p[0],p[1],p[2])
    }
    public fun toLocal(anchor:Vec3):Vec3=ModelTransform.toLocal(anchor,anchorPoint,nudge,
        placement.yawDeg,placement.pitchDeg,placement.rollDeg,effectiveScale)
    public fun verticalExtent():ModelTransform.VerticalExtent {
        val v=ModelTransform.verticalExtent(bounds,anchorPoint,effectiveScale.toDouble(),placement.pitchDeg.toDouble(),placement.rollDeg.toDouble())
        return ModelTransform.VerticalExtent(v.bottomM+nudge.y,v.topM+nudge.y)
    }
}

/** Bounds of the eight corners under a column-major affine matrix.
 * Output order min XYZ, max XYZ. Center/half extent input preserves renderer arithmetic. */
public object TransformedBounds {
    public fun worldAabb(center:FloatArray,halfExtent:FloatArray,world:FloatArray):FloatArray {
        require(center.size>=3&&halfExtent.size>=3&&world.size==16)
        val out=floatArrayOf(Float.MAX_VALUE,Float.MAX_VALUE,Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE,-Float.MAX_VALUE)
        for(sx in -1..1 step 2)for(sy in -1..1 step 2)for(sz in -1..1 step 2){
            val x=center[0]+sx*halfExtent[0];val y=center[1]+sy*halfExtent[1];val z=center[2]+sz*halfExtent[2]
            val wx=world[0]*x+world[4]*y+world[8]*z+world[12]
            val wy=world[1]*x+world[5]*y+world[9]*z+world[13]
            val wz=world[2]*x+world[6]*y+world[10]*z+world[14]
            out[0]=minOf(out[0],wx);out[1]=minOf(out[1],wy);out[2]=minOf(out[2],wz)
            out[3]=maxOf(out[3],wx);out[4]=maxOf(out[4],wy);out[5]=maxOf(out[5],wz)
        }
        return out
    }
}
