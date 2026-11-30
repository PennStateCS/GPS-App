package io.github.pennstatecs.geokit.gnss.capture

import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin

/** Origin counts among accepted observations only. Accuracy origins refer to the final epoch,
 * not the accuracy of the averaged position. A null accuracy origin means unavailable (legacy summaries may also use null for estimates).
 * DOP × UERE estimates use DERIVED_MIXED, never NMEA or PLATFORM.
 */
public data class CaptureMeasurementSummary(
    val ellipsoidalNmea: Int,
    val ellipsoidalPlatform: Int,
    val ellipsoidalOther: Int,
    val geoidNmea: Int,
    val geoidPlatform: Int,
    val geoidMixed: Int,
    val geoidOther: Int,
    val lastHorizontalAccuracy: MeasurementOrigin?,
    val lastVerticalAccuracy: MeasurementOrigin?,
)
