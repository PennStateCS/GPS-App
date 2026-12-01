package io.github.pennstatecs.geokit.ar.calibration

import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/** Descriptive independent-check diagnostics, not a statistical test or a diagnosis of datum error. */
internal object CheckResidualDiagnostics {
    /** Equal influence for every check, regardless of its registration/reporting weight.
     * Scale each component before summation to avoid overflow for finite residuals.
     * The result is target minus corrected source in ENU metres.
     */
    fun signedMean(report: ResidualReport): CalibrationPoint {
        val points = report.residuals
        require(points.isNotEmpty())
        fun mean(component: (CalibrationPoint) -> Double): Double {
            val scale = points.maxOf { abs(component(it.delta)) }
            if (scale == 0.0) return 0.0
            val normalized = points.sumOf { component(it.delta)/scale } / points.size
            return normalized.coerceIn(-1.0,1.0)*scale
        }
        return CalibrationPoint(mean { it.eastM },mean { it.northM },mean { it.upM })
    }

    /** Advisory only. Use the operator's existing check RMS limit as a comparison scale,
     * not as a new acceptance criterion. A sample mean cannot establish systematic error.
     */
    fun warnings(label: String, before: ResidualReport, after: ResidualReport,
        checkRmsLimitM: Double): List<String> = buildList {
        require(checkRmsLimitM.isFinite() && checkRmsLimitM > 0.0)
        val mean = signedMean(after)
        if (after.residuals.size >= 2) {
            fun metres(value: Double) = String.format(Locale.US,"%+.3f",value)
            if (hypot(mean.eastM,mean.northM) > checkRmsLimitM)
                add("$label: mean signed check residual E ${metres(mean.eastM)} m, N ${metres(mean.northM)} m exceeds check RMS limit in magnitude; inspect horizontal offset")
            if (abs(mean.upM) > checkRmsLimitM)
                add("$label: mean signed vertical check residual ${metres(mean.upM)} m exceeds check RMS limit in magnitude; inspect vertical offset")
        }
        // A better overall 3D statistic can conceal worsening horizontal or vertical alignment.
        if (after.spatialRmsM <= before.spatialRmsM + 1e-9) {
            if (after.horizontalRmsM > before.horizontalRmsM + 1e-9)
                add("$label worsens horizontal check-point RMS despite non-increasing 3D RMS")
            if (after.verticalRmsM > before.verticalRmsM + 1e-9)
                add("$label worsens vertical check-point RMS despite non-increasing 3D RMS")
        }
    }
}
