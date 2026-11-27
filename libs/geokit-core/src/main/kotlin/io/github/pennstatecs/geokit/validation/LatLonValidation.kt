package io.github.pennstatecs.geokit.validation

import kotlin.math.abs

/** Plausibility checks for geographic positions. */
public object LatLonValidation {

    /** Positions closer than this to 0,0 (degrees) are treated as the invalid "null island" default. */
    public const val NULL_ISLAND_EPSILON_DEG: Double = 1e-7

    /**
     * True when [latDeg]/[lonDeg] are finite, within geographic bounds, and not the 0,0 null-island
     * default (a common "no fix" / emulator placeholder). Use it as the gate before accepting a
     * captured or imported position.
     */
    public fun isValidLatLon(latDeg: Double, lonDeg: Double): Boolean =
        isValidLatitude(latDeg) && isValidLongitude(lonDeg) && !isNullIsland(latDeg, lonDeg)

    /** True when [latDeg] is finite and within -90..90 degrees (edges included). */
    public fun isValidLatitude(latDeg: Double): Boolean = latDeg.isFinite() && latDeg in -90.0..90.0

    /** True when [lonDeg] is finite and within -180..180 degrees (edges included). */
    public fun isValidLongitude(lonDeg: Double): Boolean = lonDeg.isFinite() && lonDeg in -180.0..180.0

    /**
     * True when both coordinates are closer than [NULL_ISLAND_EPSILON_DEG] to 0 (the 0,0 placeholder);
     * false for NaN. Callers that report each problem separately use this with [isValidLatitude] /
     * [isValidLongitude]; [isValidLatLon] combines all three.
     */
    public fun isNullIsland(latDeg: Double, lonDeg: Double): Boolean =
        abs(latDeg) < NULL_ISLAND_EPSILON_DEG && abs(lonDeg) < NULL_ISLAND_EPSILON_DEG
}
