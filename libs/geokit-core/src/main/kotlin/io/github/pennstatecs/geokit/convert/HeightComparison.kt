package io.github.pennstatecs.geokit.convert

/** Reference compatibility, independent of display units and application records. No epoch propagation,
 * receiver-model assumptions, or beta height comparison. A difference is target minus current. */
public object HeightComparison {
    public enum class Kind { ELLIPSOIDAL, ORTHOMETRIC, RECEIVER }
    public enum class Reason { COMPATIBLE, LOADING, REFERENCE_MISMATCH, BETA, RECEIVER_MODEL,
        FRAME_MISMATCH, EPOCH_MISMATCH, GEOID_MISMATCH, HEIGHT_UNAVAILABLE, INVALID_DIFFERENCE }
    public class Height(public val kind:Kind,public val valueM:Double?,public val reference:String,
        public val frame:String?,public val model:String?,public val version:String?,
        public val epochYear:Double?,public val beta:Boolean,public val loading:Boolean)
    public class Result(public val deltaM:Double?,public val reason:Reason)
    public fun compare(current:Height,target:Height):Result {
        fun unavailable(reason:Reason)=Result(null,reason)
        if(current.loading || target.loading)return unavailable(Reason.LOADING)
        if(current.kind!=target.kind || current.reference!=target.reference)return unavailable(Reason.REFERENCE_MISMATCH)
        if(current.beta || target.beta)return unavailable(Reason.BETA)
        if(current.kind==Kind.RECEIVER)return unavailable(Reason.RECEIVER_MODEL)
        if(current.frame.isNullOrBlank() || current.frame!=target.frame)return unavailable(Reason.FRAME_MISMATCH)
        if(current.epochYear?.isFinite()==false || target.epochYear?.isFinite()==false ||
            current.epochYear!=target.epochYear)return unavailable(Reason.EPOCH_MISMATCH)
        if(current.kind==Kind.ORTHOMETRIC && (current.model.isNullOrBlank() || current.version.isNullOrBlank() ||
            current.model!=target.model || current.version!=target.version))return unavailable(Reason.GEOID_MISMATCH)
        val a=current.valueM;val b=target.valueM
        if(a==null || b==null || !a.isFinite() || !b.isFinite())return unavailable(Reason.HEIGHT_UNAVAILABLE)
        val delta=b-a
        return if(delta.isFinite())Result(delta,Reason.COMPATIBLE) else unavailable(Reason.INVALID_DIFFERENCE)
    }
}
