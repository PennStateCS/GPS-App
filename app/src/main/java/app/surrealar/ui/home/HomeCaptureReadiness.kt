package app.surrealar.ui.home

import io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission
import io.github.pennstatecs.geokit.gnss.capture.GnssCaptureSettings
import io.github.pennstatecs.geokit.gnss.capture.resolvePolicy
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider

/** A read-only snapshot of stateless epoch admission, not a complete occupation gate. */
internal object HomeCaptureReadiness {
    fun describe(fix:Fix?,settings:GnssCaptureSettings):String {
        if(fix==null)return "Capture: waiting for attributed position"
        if(fix.provider==Provider.REPLAY)return "Capture: replay cannot be captured"
        val policy=settings.resolvePolicy(internal=fix.provider==Provider.INTERNAL)
        return when(CaptureAdmission.rejection(fix,policy)) {
            null -> "Capture: basic observation checks met; occupation checks still required"
            CaptureAdmission.Rejection.POSITION -> "Capture: invalid position"
            CaptureAdmission.Rejection.RTK -> "Capture: solution below required fix status"
            CaptureAdmission.Rejection.CORRECTIONS -> "Capture: corrections missing or too old"
            CaptureAdmission.Rejection.HEIGHT -> "Capture: ellipsoidal height unavailable"
            CaptureAdmission.Rejection.VERTICAL_ACCURACY -> "Capture: invalid vertical accuracy"
        }
    }
}
