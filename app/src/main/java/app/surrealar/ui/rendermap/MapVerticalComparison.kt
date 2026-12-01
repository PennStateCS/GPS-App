package app.surrealar.ui.rendermap

import app.surrealar.coords.ElevationDetail
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.convert.HeightComparison
import io.github.pennstatecs.geokit.convert.HeightComparison.Reason

/** App reference/units adapter and presentation strings; policy lives in GeoKit. */
internal object MapVerticalComparison {
    data class Result(val deltaM:Double?,val reason:String)
    internal fun height(e:ElevationDetail):HeightComparison.Height {
        val kind=when(e.vertical){
            VerticalReference.ELLIPSOIDAL->HeightComparison.Kind.ELLIPSOIDAL
            VerticalReference.RECEIVER_MSL->HeightComparison.Kind.RECEIVER
            else->HeightComparison.Kind.ORTHOMETRIC
        }
        val value=if(kind==HeightComparison.Kind.ELLIPSOIDAL)e.ellipsoidalHeight else e.orthometricHeight
        return HeightComparison.Height(kind,value?.times(e.unit.metersPerUnit),e.verticalReference,
            e.ellipsoidalFrame,e.geoidModel,e.geoidVersion,e.epochYear,e.beta,e.loading)
    }
    fun compare(current:ElevationDetail,target:ElevationDetail):Result {
        val r=HeightComparison.compare(height(current),height(target))
        val text=when(r.reason){
            Reason.COMPATIBLE->current.verticalReference
            Reason.LOADING->"Height data loading"
            Reason.REFERENCE_MISMATCH->"Different vertical references"
            Reason.BETA->"Beta height comparison not enabled"
            Reason.RECEIVER_MODEL->"Receiver height model not verified"
            Reason.FRAME_MISMATCH->"Height frame mismatch or unknown"
            Reason.EPOCH_MISMATCH->"Height epochs differ; no propagation"
            Reason.GEOID_MISMATCH->"Geoid model/version mismatch or unknown"
            Reason.HEIGHT_UNAVAILABLE->"Height unavailable"
            Reason.INVALID_DIFFERENCE->"Invalid height difference"
        }
        return Result(r.deltaM,text)
    }
}
