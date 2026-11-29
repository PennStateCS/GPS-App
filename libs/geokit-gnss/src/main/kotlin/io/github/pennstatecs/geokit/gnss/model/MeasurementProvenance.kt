package io.github.pennstatecs.geokit.gnss.model

/** Origin of a measurement, not a statement about its accuracy. */
public enum class MeasurementOrigin { NMEA, PLATFORM, DERIVED_MIXED, UNKNOWN }

/** Null indicates no recorded origin; never infer that a missing tag means NMEA. */
public data class MeasurementProvenance(
    val ellipsoidalHeight: MeasurementOrigin? = null,
    val orthometricHeight: MeasurementOrigin? = null,
    val geoidSeparation: MeasurementOrigin? = null,
    val horizontalAccuracy: MeasurementOrigin? = null,
    val verticalAccuracy: MeasurementOrigin? = null,
)
