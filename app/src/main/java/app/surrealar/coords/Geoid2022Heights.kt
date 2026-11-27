package app.surrealar.coords

import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.geoid.GeoidResult
import java.time.LocalDate
import java.util.Locale

interface TimeDependentGeoid : io.github.pennstatecs.geokit.geoid.TimeDependentGeoid

class Geoid2022TimeDependent(
    model: Geoid2022Model,
    guard: (() -> GeoidResult) -> GeoidResult = { it() },
) : TimeDependentGeoid {
    private val delegate = io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent(model, guard)
    override val info: GeoidModelInfo get() = delegate.info
    override fun undulationAt(latDeg: Double, lonDeg: Double, epochYear: Double): GeoidResult =
        delegate.undulationAt(latDeg, lonDeg, epochYear)
}

/** Coordinate epoch → calendar day, for NGS's day-based GEOID2022 time formula. */
object Geoid2022Epoch {
    /**
     * The UTC calendar day of the decimal year [epochYear], the inverse of the capture-time decimal year
     * (which turns the capture/fix time into the app's coordinate epochs): fraction of the UTC year → instant →
     * UTC date. Exact to the day for every epoch the app produces.
     */
    fun utcDate(epochYear: Double): LocalDate =
        LocalDate.ofEpochDay(io.github.pennstatecs.geokit.geoid.geoid2022EpochDay(epochYear))
}

/** Labels of GEOID2022 (beta) heights: always beta, always with the NGS dataset version and the epoch of N. */
object Geoid2022Labels {
    /** Vertical datum label next to a height (toolbar, height text): "NAPGD2022 beta". */
    const val VERTICAL_LABEL: String = "${Geoid2022Model.VERTICAL_DATUM} beta"

    /** Model and NGS dataset version: "GEOID2022 (beta beta_v0a)". */
    const val MODEL: String = "GEOID2022 (beta ${Geoid2022Model.NGS_VERSION})"

    /** Height provenance in system summaries / CSV: "GEOID2022 (beta beta_v0a) epoch 2026.886". */
    fun note(epochYear: Double): String = String.format(Locale.US, "%s epoch %.3f", MODEL, epochYear)

    /**
     * Toolbar height label (≤ 10 characters, like "NAVD88", "EGM2008", "H rcvr"): "NAPGD2022β". The datum
     * name with a beta mark, never NAVD88 / MSL; model, version and epoch are on Details and in the long-press
     * help.
     */
    const val TOOLBAR_LABEL: String = "${Geoid2022Model.VERTICAL_DATUM}β"

    /** Short caution shown with beta results. */
    const val CAUTION: String = "Preliminary NGS beta product, not for authoritative survey results."
}
