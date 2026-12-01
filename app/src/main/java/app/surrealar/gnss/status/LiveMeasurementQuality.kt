package app.surrealar.gnss.status

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin

/** Shared interpretation of the original GeoKit observation, not a new accuracy estimator. */
internal object LiveMeasurementQuality {
    fun horizontal(fix:Fix):Double?=fix.hAccM?.takeIf { it.isFinite() && it>0 }
    fun reported(origin:MeasurementOrigin?)=origin==MeasurementOrigin.NMEA || origin==MeasurementOrigin.PLATFORM
    fun horizontalReported(fix:Fix)=reported(fix.provenance?.measurements?.horizontalAccuracy)
    fun originLabel(origin:MeasurementOrigin?)=when(origin) {
        MeasurementOrigin.NMEA -> "NMEA"
        MeasurementOrigin.PLATFORM -> "Platform"
        MeasurementOrigin.DERIVED_MIXED -> "Derived/mixed"
        else -> "Origin unknown"
    }
}
