package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.*

/** Identity evaluation of the renderer-resolved stored placement; never fits or applies a move. */
internal object RegistrationStoredVerification {
    fun report(inputs:RegistrationCalculation.Inputs,criteria:RegistrationQuality.Criteria,provenance:String):String {
        val identity=HeadingTransform(0.0,CalibrationPoint(0.0,0.0,0.0))
        fun evaluate(points:List<ControlPoint>)=points.takeIf { it.isNotEmpty() }?.let {
            ControlPointCalibration.evaluate(identity,it)
        }
        val fit=evaluate(inputs.fit);val check=evaluate(inputs.check)
        fun summary(label:String,r:ResidualReport?)=if(r==null)"$label unavailable" else
            String.format(java.util.Locale.US,"%s (%d): H / V / 3D RMS %.4f / %.4f / %.4f m; max 3D %.4f m",
                label,r.residuals.size,r.horizontalRmsM,r.verticalRmsM,r.spatialRmsM,r.maxSpatialM)
        val failures=buildList {
            if(fit==null)add("No fit controls")
            else if(fit.spatialRmsM>criteria.maxFitRmsM)add("Fit 3D RMS exceeds limit")
            if(inputs.check.size<criteria.minChecks)add("Too few independent checks")
            if(check==null)add("Independent verification unavailable")
            else {
                if(check.spatialRmsM>criteria.maxCheckRmsM)add("Check 3D RMS exceeds limit")
                if(check.maxSpatialM>criteria.maxCheckPointM)add("Maximum check error exceeds limit")
            }
        }
        return listOf("Current stored placement evaluated without refitting or changing placement.",
            provenance,summary("Fit controls",fit),summary("Independent checks",check),
            if(failures.isEmpty())"Meets evaluated residual/count limits only" else failures.joinToString("\n"),
            "Parameter uncertainty and field tracking accuracy are not verified. Reobserve independent survey targets in the field; an old application event is not proof of current alignment."
        ).joinToString("\n\n")
    }
}
