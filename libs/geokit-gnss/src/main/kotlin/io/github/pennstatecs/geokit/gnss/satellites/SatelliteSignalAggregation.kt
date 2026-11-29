package io.github.pennstatecs.geokit.gnss.satellites

import io.github.pennstatecs.geokit.gnss.bus.adapters.GsvEntry
import io.github.pennstatecs.geokit.gnss.bus.adapters.GsvMessage

/** Merge signals of the same physical satellite without conflating constellations. */
public object SatelliteSignalAggregation {
    public fun messages(messages: List<GsvMessage>): List<GsvMessage> =
        messages.groupBy { it.constellation }.map { (constellation, group) ->
            GsvMessage(constellation, group.flatMap { it.entries }.groupBy { it.svid }.map { (_, signals) ->
                val best = signals.maxByOrNull { it.snrDbHz?.takeIf { v -> v.isFinite() && v > 0 } ?: Double.NEGATIVE_INFINITY }!!
                best.copy(snrDbHz = best.snrDbHz?.takeIf { it.isFinite() && it > 0 },
                    usedInFix = signals.any { it.usedInFix == true })
            })
        }

    public fun counts(messages: List<GsvMessage>): Pair<Int, Int> {
        val entries = messages(messages).flatMap { it.entries }
        return entries.count { it.usedInFix == true } to entries.size
    }
}
