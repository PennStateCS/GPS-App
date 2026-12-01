package app.surrealar.ui.rendermap

import app.surrealar.coords.ElevationDetail
import app.surrealar.settings.model.VerticalReference

/** Compare explicitly compatible GeoKit-produced heights. No receiver-MSL model assumptions,
 * no epoch propagation and no beta height comparison. Difference is target minus current. */
internal object MapVerticalComparison {
    data class Result(val deltaM:Double?,val reason:String)
    fun compare(current:ElevationDetail,target:ElevationDetail):Result {
        fun unavailable(reason:String)=Result(null,reason)
        if(current.loading || target.loading)return unavailable("Height data loading")
        if(current.vertical!=target.vertical || current.verticalReference!=target.verticalReference)
            return unavailable("Different vertical references")
        if(current.beta || target.beta)return unavailable("Beta height comparison not enabled")
        if(current.vertical==VerticalReference.RECEIVER_MSL)return unavailable("Receiver height model not verified")
        if(current.ellipsoidalFrame.isNullOrBlank() || current.ellipsoidalFrame!=target.ellipsoidalFrame)
            return unavailable("Height frame mismatch or unknown")
        if(current.epochYear!=target.epochYear && (current.epochYear!=null || target.epochYear!=null))
            return unavailable("Height epochs differ; no propagation")
        val ellipsoid=current.vertical==VerticalReference.ELLIPSOIDAL
        if(!ellipsoid && (current.geoidModel.isNullOrBlank() || current.geoidVersion.isNullOrBlank() ||
                current.geoidModel!=target.geoidModel || current.geoidVersion!=target.geoidVersion))
            return unavailable("Geoid model/version mismatch or unknown")
        val a=if(ellipsoid)current.ellipsoidalHeight else current.orthometricHeight
        val b=if(ellipsoid)target.ellipsoidalHeight else target.orthometricHeight
        if(a==null || b==null || !a.isFinite() || !b.isFinite())return unavailable("Height unavailable")
        val delta=b*target.unit.metersPerUnit-a*current.unit.metersPerUnit
        return if(delta.isFinite())Result(delta,current.verticalReference) else unavailable("Invalid height difference")
    }
}
