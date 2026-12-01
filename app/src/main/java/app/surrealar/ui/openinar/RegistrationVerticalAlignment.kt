package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*
import kotlin.math.hypot
import kotlin.math.sqrt

/** Vertical-only candidate; the existing 3D acceptance limits still apply.
 * Relative weights and exact source heights are assumed; no AR or GNSS accuracy claim.
 */
internal object RegistrationVerticalAlignment {
    const val NAME = "Vertical only"

    data class Result(val transform:HeadingTransform,val fit:ResidualReport,val check:ResidualReport?,
        val conditionalUpSigmaM:Double?,val failures:List<String>)

    fun calculate(inputs:RegistrationCalculation.Inputs,criteria:RegistrationQuality.Criteria):Result? {
        val controls=inputs.fit
        if(controls.isEmpty()) return null
        // Delegate the weighted mean to the canonical GeoKit translation solver, using
        // the vertical components only. Evaluate the full original ENU residuals afterward.
        fun vertical(p:CalibrationPoint)=CalibrationPoint(0.0,0.0,p.upM)
        val projected=controls.map { ControlPoint(it.id,vertical(it.source),vertical(it.target),it.weight) }
        val transform=ControlPointCalibration.fitTranslation(projected).transform
        val fit=ControlPointCalibration.evaluate(transform,controls)
        val check=inputs.check.takeIf { it.isNotEmpty() }?.let { ControlPointCalibration.evaluate(transform,it) }
        // sqrt(sum(w*rU^2) / ((n-1)*sum(w))). Normalize weights for relative importance
        // and use hypot rather than squaring large residuals. Only Up is estimated.
        val sigma=if(controls.size<2)null else {
            val max=controls.maxOf { it.weight }
            val weights=controls.map { it.weight/max }
            val norm=fit.residuals.indices.fold(0.0) { h,i ->
                hypot(h,sqrt(weights[i])*fit.residuals[i].delta.upM)
            }
            (norm/sqrt(weights.sum())/sqrt((controls.size-1).toDouble())).takeIf { it.isFinite() }
        }
        val failures=buildList {
            if(fit.spatialRmsM>criteria.maxFitRmsM)add("Fit 3D RMS exceeds limit")
            if(inputs.check.size<criteria.minChecks)add("Too few independent checks")
            if(check!=null && check.spatialRmsM>criteria.maxCheckRmsM)add("Check 3D RMS exceeds limit")
            if(check!=null && check.maxSpatialM>criteria.maxCheckPointM)add("Maximum check error exceeds limit")
            if(sigma==null)add("Conditional uncertainty unavailable")
            else if(sigma>criteria.maxParameterSigmaM)add("Vertical parameter uncertainty exceeds limit")
        }
        return Result(transform,fit,check,sigma,failures)
    }

    fun describe(result:Result):String {
        fun summary(label:String,r:ResidualReport?)=if(r==null)"$label unavailable" else
            String.format(java.util.Locale.US,"%s H / V / 3D RMS %.4f / %.4f / %.4f m; max 3D %.4f m",
                label,r.horizontalRmsM,r.verticalRmsM,r.spatialRmsM,r.maxSpatialM)
        val sigma=result.conditionalUpSigmaM?.let { String.format(java.util.Locale.US,"%.4f m",it) } ?: "unavailable"
        return listOf(String.format(java.util.Locale.US,"Vertical only: Up correction %+.4f m",result.transform.translation.upM),
            "East, North, heading, tilt and scale unchanged.",
            summary("Fit after",result.fit),summary("Check after",result.check),
            "Conditional Up parameter sigma: $sigma (vertical residuals only; not field accuracy)",
            if(result.failures.isEmpty())"Meets configured numerical criteria" else result.failures.joinToString("; ",prefix="Criteria not met: ")
        ).joinToString("\n")
    }
}
