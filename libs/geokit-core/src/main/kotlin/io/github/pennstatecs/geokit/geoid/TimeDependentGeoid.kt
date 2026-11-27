package io.github.pennstatecs.geokit.geoid

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.floor

/** A time-dependent geoid lookup at a decimal-year coordinate epoch. */
public interface TimeDependentGeoid {
    public val info: GeoidModelInfo
    public fun undulationAt(latDeg: Double, lonDeg: Double, epochYear: Double): GeoidResult
}

/**
 * GEOID2022 at the UTC calendar day corresponding to a decimal-year epoch.
 * [guard] can enforce caller-specific nonblocking loading policy.
 */
public class Geoid2022TimeDependent(
    private val model: Geoid2022Model,
    private val guard: (() -> GeoidResult) -> GeoidResult = { it() },
) : TimeDependentGeoid {
    override val info: GeoidModelInfo get() = model.info

    override fun undulationAt(latDeg: Double, lonDeg: Double, epochYear: Double): GeoidResult {
        val date = LocalDate.ofEpochDay(geoid2022EpochDay(epochYear))
        return guard { model.undulationAt(latDeg, lonDeg, date.year, date.monthValue, date.dayOfMonth) }
    }
}

/** Decimal-year coordinate epoch to UTC epoch-day, matching capture-time decimal years. */
public fun geoid2022EpochDay(epochYear: Double): Long {
    require(epochYear.isFinite()) { "epoch must be finite, was $epochYear" }
    val year = floor(epochYear).toInt()
    val start = LocalDate.of(year, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val end = LocalDate.of(year + 1, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val ms = start + floor((epochYear - year) * (end - start)).toLong()
    return Instant.ofEpochMilli(ms.coerceIn(start, end - 1)).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()
}
