package app.surrealar.coords

import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.LinearUnit
import app.surrealar.settings.model.OutputDatum
import java.util.Locale

/** Display strings for [ConvertedPosition] (shared by toolbar, detail screen, labels, export). */
object CoordinateFormat {
    private fun grouped(v: Double, decimals: Int) = String.format(Locale.US, "%,.${decimals}f", v)

    /** Decimals for grid values / heights: mm-level in metres, 0.01 in feet. */
    fun linearDecimals(unit: LinearUnit) = if (unit == LinearUnit.METERS) 3 else 2

    /** One line: "N 435,037.47 · E 2,442,754.19 ftUS" or "41.34769028, -76.02259178". */
    fun horizontal(p: ConvertedPosition, latLonDecimals: Int = 8): String =
        if (p.easting == null || p.northing == null)
            String.format(Locale.US, "%.${latLonDecimals}f, %.${latLonDecimals}f", p.latDeg, p.lonDeg)
        else {
            val d = linearDecimals(p.unit)
            "N ${grouped(p.northing, d)} · E ${grouped(p.easting, d)} ${p.unit.suffix}"
        }

    /** "1,286.74 ftUS NAVD88", or "—" with no height. */
    fun height(p: ConvertedPosition): String =
        p.height?.let { "${grouped(it, linearDecimals(p.unit))} ${p.unit.suffix} ${p.verticalLabel}" } ?: "—"

    /**
     * [height], except that a height whose model data is still loading reads "GEOID2022 data is loading"
     * (the reason) instead of "—": a clear loading state, never a stale or substituted value.
     */
    fun heightOrLoading(p: ConvertedPosition): String =
        if (p.height == null && p.heightLoading) p.heightUnavailableReason ?: "height data is loading" else height(p)

    /**
     * The output frame for display: the datum label ("WGS84 (ITRF2014)", "NAD83(2011)"), or for
     * ITRF2020 the frame with its coordinate epoch, "ITRF2020 epoch 2026.886", and for a 2022 beta frame
     * "NATRF2022 (beta) epoch 2026.886".
     */
    fun datumLabel(p: ConvertedPosition): String {
        val epoch = p.epochYear
        val f2022 = p.datum.frame2022
        return when {
            p.datum == OutputDatum.ITRF2020 && epoch != null -> String.format(Locale.US, "ITRF2020 epoch %.3f", epoch)
            f2022 != null && epoch != null -> Nsrs2022FrameLabels.datumLabel(f2022, epoch)
            else -> p.datum.label
        }
    }

    /**
     * Short system description: "NAD83(2011) · SPCS 3701 · ftUS · NAVD88" (+ an outside-zone warning). A beta
     * height adds its provenance after the vertical label:
     * "WGS84 (ITRF2014) · m · NAPGD2022 beta · GEOID2022 (beta beta_v0a) epoch 2026.886". A 2022 beta frame adds
     * its dataset at the end ("NATRF2022 (beta) epoch 2026.886 · m · H rcvr · EPP2022 beta 2025-06-16"); SPCS2022
     * starts with the zone: "SPCS2022 421001 (beta) · NATRF2022 epoch 2026.886 · m · H rcvr · EPP2022 beta … · NGS
     * beta zones 2026-05-14". A fallback note ([ConvertedPosition.systemNote]) comes last.
     */
    fun systemSummary(p: ConvertedPosition): String {
        val f2022 = p.datum.frame2022
        val epoch = p.epochYear
        val head = if (p.horizontal == HorizontalSystem.SPCS2022 && p.zoneLabel != null && f2022 != null && epoch != null)
            listOf(p.zoneLabel, Nsrs2022FrameLabels.frameEpoch(f2022, epoch))
        else listOfNotNull(datumLabel(p), p.zoneLabel)
        return (head + listOfNotNull(p.unit.suffix, p.verticalLabel, p.heightModelNote,
            if (p.outsideZone) "outside zone" else null, p.frameNote, p.systemNote)).joinToString(" · ")
    }

    /** Copyable text: "N 435037.47, E 2442754.19 ftUS (NAD83(2011) SPCS 3701)" or "lat, lon". No grouping commas. */
    fun copyText(p: ConvertedPosition): String =
        if (p.easting == null || p.northing == null)
            String.format(Locale.US, "%.8f, %.8f", p.latDeg, p.lonDeg)
        else {
            val d = linearDecimals(p.unit)
            String.format(Locale.US, "N %.${d}f, E %.${d}f %s (%s %s)", p.northing, p.easting, p.unit.suffix,
                datumLabel(p), p.zoneLabel.orEmpty()).trimEnd()
        }

    /** A length in [unit] with a fixed precision: "12.346 m", "40.50 ftUS". */
    fun length(meters: Double, unit: LinearUnit, decimals: Int = linearDecimals(unit)): String =
        "${grouped(unit.fromMeters(meters), decimals)} ${unit.suffix}"

    /** Signed length ("+0.42 ftUS", "−1.250 m") for stakeout deltas. */
    fun delta(meters: Double, unit: LinearUnit, decimals: Int = linearDecimals(unit)): String {
        val v = unit.fromMeters(meters)
        val s = String.format(Locale.US, "%.${decimals}f", kotlin.math.abs(v))
        return (if (v < 0 && s.any { it in '1'..'9' }) "−" else "+") + s + " " + unit.suffix
    }

    /**
     * A distance with precision that falls off with size (walking/stakeout readouts). Metres:
     * "0.42 m", "4.2 m", "42 m", "1.2 km". Feet: "1.37 ftUS", "13.7 ftUS", "137 ftUS", "1.20 mi"
     * (statute mile beyond 5,280 ft).
     */
    fun distance(meters: Double, unit: LinearUnit): String {
        if (unit == LinearUnit.METERS) return when {
            meters < 1.0 -> String.format(Locale.US, "%.2f m", meters)
            meters < 10.0 -> String.format(Locale.US, "%.1f m", meters)
            meters < 1000.0 -> String.format(Locale.US, "%.0f m", meters)
            else -> String.format(Locale.US, "%.1f km", meters / 1000.0)
        }
        val ft = unit.fromMeters(meters)
        return when {
            ft < 10.0 -> String.format(Locale.US, "%.2f %s", ft, unit.suffix)
            ft < 100.0 -> String.format(Locale.US, "%.1f %s", ft, unit.suffix)
            ft < 5280.0 -> String.format(Locale.US, "%,.0f %s", ft, unit.suffix)
            else -> String.format(Locale.US, "%.2f mi", meters / 1609.344)
        }
    }
}
