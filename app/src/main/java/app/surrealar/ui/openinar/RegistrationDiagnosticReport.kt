package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationAssessment

/** Organize advisory diagnostics separately from configured acceptance failures.
 * Preserve every diagnostic verbatim; unrecognized future messages remain visible.
 */
internal object RegistrationDiagnosticReport {
    fun format(result:RegistrationAssessment.Result,vertical:RegistrationVerticalAlignment.Result?=null):String=buildString {
        appendLine("${result.fitCount} fit controls / ${result.checkCount} independent checks")
        appendLine("Advisory diagnostics are not field-accuracy estimates or automatic corrections.")
        val warnings=result.assessment.warnings.toMutableList()
        fun section(title:String,match:(String)->Boolean) {
            val selected=warnings.filter(match)
            if(selected.isEmpty()) return
            appendLine();appendLine(title)
            selected.forEach { appendLine("• $it") }
            warnings.removeAll(selected.toSet())
        }
        section("Model and coordinate provenance") {
            it.contains("provenance",true)||it.contains("anchor-relative",true)||it.contains("epoch",true)
        }
        section("Control network and coverage") {
            it.contains("coverage",true)||it.contains("collinear",true)||it.contains("control spread",true)||
                it.contains("weights are concentrated",true)||it.contains("redundancy",true)||
                it.contains("No independent check",true)||it.contains("Only one independent check",true)
        }
        section("Conditional uncertainty and site sensitivity") {
            it.contains("conditional",true)||it.contains("held-out",true)||it.contains("farthest independent",true)
        }
        section("Independent-check residuals and scale trends") {
            it.contains("check",true)||it.contains("radial trend",true)
        }
        section("Other diagnostics") { true }
        if(result.geometry.isNotEmpty()) {
            appendLine();appendLine("Control geometry by registration model (pre-solve; not accuracy)")
            result.geometry.forEach { appendLine("• "+RegistrationGeometryGuidance.describe(it)) }
        }
        appendLine();appendLine("Configured acceptance criteria — "+if(result.quality.criteria.enforce)"enforced" else "advisory")
        fun criteria(name:String,failures:List<String>?) {
            appendLine(name+": "+when {
                failures==null -> "unavailable"
                failures.isEmpty() -> "meets configured numerical criteria"
                else -> failures.joinToString("; ")
            })
        }
        criteria("Vertical only",vertical?.failures)
        criteria("Translation",result.quality.translation?.failures)
        criteria("Heading",result.quality.heading?.failures)
        criteria("Robust heading",result.quality.robust?.failures)
    }
}
