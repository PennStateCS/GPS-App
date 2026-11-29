package io.github.pennstatecs.geokit.gnss.accuracy

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.receiver.AccuracyClass

/**
 * Estimates position accuracy for a fix: horizontal as a 68 % radius (app-wide meaning of hAccM,
 * see [io.github.pennstatecs.geokit.accuracy.HorizontalAccuracy]), vertical as 1σ.
 *
 * Receiver-reported values are preferred (GST is already converted to a 68 % radius in NmeaFuser;
 * $..ACCURACY and Android Location.accuracy are 68 % radii as reported). When none is available,
 * the estimator falls back to DOP × UERE for the fix type; HDOP × UERE is a horizontal RMS, scaled
 * by 1.515/√2 ≈ 1.071 to a 68 % radius.
 */
public object AccuracyEstimator {

    /**
     * An accuracy estimate in metres: [horizontalM] is a 68 % horizontal radius, [verticalM] is 1σ; either is null when
     * it could not be estimated (never 0 for unknown). [reported] is true when the values are the receiver's own report
     * (GST, $..ACCURACY, Location.accuracy), false for a DOP × UERE estimate or no value — never label an estimate as
     * reported.
     */
    public data class AccuracyEstimate(
        val horizontalM: Double?,
        val verticalM: Double?,
        val reported: Boolean = false,
    )

    /**
     * Returns the horizontal accuracy (68 % radius) and vertical accuracy (1σ) in metres for [fix],
     * falling back to DOP × UERE from [uereTable] when the receiver reported none.
     *
     * The result may contain null values when the receiver did not report GST
     * accuracy and the fix does not include enough DOP data for a fallback estimate.
     */
    public fun estimate(fix: Fix, uereTable: UereTable): AccuracyEstimate {
        /*
         * GST is the best available source because it reflects the receiver's own
         * solution statistics. Preserve partial GST data if only one axis is present.
         */
        if (fix.hAccM != null || fix.vAccM != null) {
            return AccuracyEstimate(fix.hAccM, fix.vAccM, reported = true)
        }

        /*
         * Fall back to DOP × UERE when receiver-reported accuracy is missing.
         * This is an estimate, not a replacement for receiver-provided error stats.
         */
        // No position solution (NONE/INVALID) → no estimate, rather than a number.
        // The receiver's accuracy class, stamped on the fix by its source from the active profile;
        // unstamped fixes use the class their provider always used.
        val accuracyClass = fix.accuracyClass ?: AccuracyClass.defaultFor(fix.provider)
        val uere = uereTable.uere(accuracyClass, fix.rtkStatus) ?: return AccuracyEstimate(null, null)
        // HDOP × UERE is already a horizontal RMS (≈ 1.41σ per axis), so only the RMS → 68 %-radius
        // step applies (×1.515/√2 ≈ 1.071) to agree with GST, $..ACCURACY and Location.accuracy.
        // VDOP × UERE stays a 1σ vertical, like every other vertical source.
        val horizontalMeters = fix.hDop?.let { io.github.pennstatecs.geokit.accuracy.HorizontalAccuracy.r68FromHorizontalRms(it * uere) }
        val verticalMeters = fix.vDop?.times(uere)

        return AccuracyEstimate(horizontalM = horizontalMeters, verticalM = verticalMeters)
    }
}