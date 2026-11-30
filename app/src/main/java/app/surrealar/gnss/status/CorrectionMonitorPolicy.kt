package app.surrealar.gnss.status

import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeMonitor

/** Field-tuned app policy; classification and hysteresis are owned by GeoKit. */
internal fun newCorrectionAgeMonitor(agingS: Double): CorrectionAgeMonitor =
    CorrectionAgeMonitor(agingS, GnssStatusInterpreter.STALE_CORRECTION_S, 2.0, 3_000L)
