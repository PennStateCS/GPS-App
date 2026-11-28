package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyStatus
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity

/**
 * How each point's AR anchor gets its height (Settings → AR Display → Default Altitude Mode, and the
 * AR toolbar button). The height used is always the **target point's own** stored WGS84 ellipsoidal height (a ground
 * mark), never the user's current antenna or camera height; visualization never changes a stored coordinate.
 *
 *  - [AUTO] (default): per point. The stored height is used only when it is finite **and** its vertical accuracy is
 *    a valid figure (geokit [VerticalAccuracyValidity]: finite, > 0, not an invalid marker such as 999 m) of at most
 *    [MAX_VERTICAL_ACCURACY_M]. A missing accuracy is unverified — the RTK status alone (FIX / FLOAT) is not
 *    evidence of vertical accuracy — so such a point, like an inaccurate or invalid one or one without a height, is
 *    anchored on terrain and snapped to the ground ARCore detects.
 *  - [STORED]: explicit user override — every point with a finite stored height uses it, whatever its accuracy
 *    (unverified accuracy is accepted on purpose). A point with no stored height goes on terrain
 *    ([Choice.TERRAIN_STORED_UNAVAILABLE]) and the user is told so.
 *  - [TERRAIN]: every point on terrain, ignoring stored heights.
 *
 * A stored height of exactly 0.0 m is a real height (not "missing"); only null / NaN / infinite is missing.
 * Pure (no ARCore types) → unit-tested. Behaviour change 2026-11-28: AUTO no longer trusts RTK FIX/FLOAT without an
 * accuracy figure, rejects invalid (≤ 0, NaN, marker) accuracies, and no height falls back to the live fix height.
 */
object AltitudePolicy {
    const val AUTO = "AUTO"
    const val STORED = "STORED"
    const val TERRAIN = "TERRAIN"

    /** Stored heights better than this (m, vertical 1σ) are used as-is in AUTO. */
    const val MAX_VERTICAL_ACCURACY_M = 0.5

    /** Unknown/legacy values fall back to the default, AUTO. */
    fun normalize(mode: String?): String = when (mode) { STORED, TERRAIN -> mode; else -> AUTO }

    /** Toolbar cycle: Auto → Stored → Terrain → Auto. */
    fun next(mode: String): String = when (normalize(mode)) { AUTO -> STORED; STORED -> TERRAIN; else -> AUTO }

    fun label(mode: String): String = when (normalize(mode)) { STORED -> "Stored"; TERRAIN -> "Terrain"; else -> "Auto" }

    /** Why a point got the height it did (logs). */
    enum class Choice(val onTerrain: Boolean) {
        STORED_ACCURATE(false),            // AUTO: valid vertical accuracy within the limit
        STORED_FORCED(false),              // STORED mode, stored height present (accuracy not checked: user override)
        TERRAIN_INACCURATE(true),          // AUTO: valid vertical accuracy above the limit
        TERRAIN_ACCURACY_INVALID(true),    // AUTO: accuracy ≤ 0, NaN/infinite or an invalid marker (e.g. 999 m)
        TERRAIN_ACCURACY_UNVERIFIED(true), // AUTO: no vertical accuracy recorded (RTK status alone is not evidence)
        TERRAIN_NO_HEIGHT(true),           // AUTO: no stored height
        TERRAIN_STORED_UNAVAILABLE(true),  // STORED mode, but the point has no stored height
        TERRAIN_FORCED(true),              // TERRAIN mode
    }

    /** The point's stored ellipsoidal height when it is usable (finite; 0.0 is a real height), else null. */
    fun storedAnchorHeightM(storedAltM: Double?): Double? = storedAltM?.takeIf { it.isFinite() }

    fun choose(mode: String, storedAltM: Double?, verticalAccuracyM: Double?): Choice {
        val hasHeight = storedAnchorHeightM(storedAltM) != null
        return when (normalize(mode)) {
            STORED -> if (hasHeight) Choice.STORED_FORCED else Choice.TERRAIN_STORED_UNAVAILABLE
            TERRAIN -> Choice.TERRAIN_FORCED
            else -> when {
                !hasHeight -> Choice.TERRAIN_NO_HEIGHT
                else -> when (VerticalAccuracyValidity.classify(verticalAccuracyM)) {
                    VerticalAccuracyStatus.NOT_REPORTED -> Choice.TERRAIN_ACCURACY_UNVERIFIED
                    VerticalAccuracyStatus.INVALID -> Choice.TERRAIN_ACCURACY_INVALID
                    VerticalAccuracyStatus.VALID ->
                        if (verticalAccuracyM!! <= MAX_VERTICAL_ACCURACY_M) Choice.STORED_ACCURATE else Choice.TERRAIN_INACCURATE
                }
            }
        }
    }
}
