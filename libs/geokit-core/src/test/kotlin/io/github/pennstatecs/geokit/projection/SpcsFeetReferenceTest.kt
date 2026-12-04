package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.convert.LengthUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Foot-unit SPCS83 zones against PROJ 9.8.1 with the official EPSG foot CRS definitions
 * (src/test/resources/coords/spcs83_feet_vectors.csv, 936 points in 104 zones: 92 US survey foot, 12 international
 * foot). The library projects in metres; these zones are the metre zone divided by the foot length, so this checks both
 * that the zone parameters match EPSG's foot definitions (false eastings such as 2 000 000 ftUS are not round in metres)
 * and that each state's foot is the right one. Mixing the two feet moves a coordinate by 2 ppm: about 4 ft at
 * 2 000 000 ft, far beyond the tolerance here.
 */
class SpcsFeetReferenceTest {
    private class Row(val metreEpsg: Int, val footEpsg: Int, val unit: LengthUnit, val lat: Double, val lon: Double, val e: Double, val n: Double)
    private val rows = File("src/test/resources/coords/spcs83_feet_vectors.csv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).map { l ->
            val f = l.split(',')
            Row(f[0].toInt(), f[1].toInt(), if (f[2] == "ftUS") LengthUnit.US_SURVEY_FOOT else LengthUnit.INTERNATIONAL_FOOT,
                f[3].toDouble(), f[4].toDouble(), f[5].toDouble(), f[6].toDouble())
        }

    /** PROJ metre results for the same points (spcs83_vectors.csv), keyed by zone and point. */
    private val metre = File("src/test/resources/coords/spcs83_vectors.csv").readLines().drop(1).filter { it.isNotBlank() }
        .associate { l -> val f = l.split(','); Triple(f[0].toInt(), f[1].toDouble(), f[2].toDouble()) to (f[3].toDouble() to f[4].toDouble()) }

    /**
     * Within PROJ alone (no library code): each EPSG foot zone is its metre zone divided by the right foot plus a
     * CONSTANT false-origin offset. The offsets come from rounding the false origin in one of the units: EPSG writes
     * most US-survey-foot origins to 0.001 ft (656 166.667 for 200 000 m: 3.3 × 10⁻⁴ ft), Oregon's international-foot
     * origins likewise, and North Carolina defines 2 000 000 ftUS exactly while the metre zone uses 609 601.22 m
     * (609 601.219 2 m exactly), 2.6 × 10⁻³ ft (0.8 mm). This library projects with the metre definitions, so its foot
     * coordinates carry those offsets relative to EPSG's foot CRSs.
     */
    @Test fun `EPSG foot zones are the metre zones divided by the right foot up to a constant origin offset`() {
        val byZone = rows.groupBy { it.footEpsg }
        var worstOffset = 0.0; var worstSpread = 0.0; var ncOffset = 0.0
        for ((foot, rs) in byZone) {
            val de = rs.map { r -> metre.getValue(key(r)).first / r.unit.metresPerUnit - r.e }
            val dn = rs.map { r -> metre.getValue(key(r)).second / r.unit.metresPerUnit - r.n }
            // A unit or scale error would grow with the coordinate; an origin offset is the same at every point.
            worstSpread = maxOf(worstSpread, de.max() - de.min(), dn.max() - dn.min())
            worstOffset = maxOf(worstOffset, de.maxOf { abs(it) }, dn.maxOf { abs(it) })
            if (foot == 6543) ncOffset = de.average()
        }
        println("SPCS feet definitional: worst constant offset $worstOffset ft, worst within-zone spread $worstSpread ft, North Carolina ${ncOffset} ft")
        assertTrue("spread $worstSpread", worstSpread <= 4e-6)   // vectors written to 1e-6 ft
        assertTrue("offset $worstOffset", worstOffset <= 0.003)
        assertEquals((609601.22 - 2_000_000 * 1200.0 / 3937.0) / (1200.0 / 3937.0), ncOffset, 2e-6)
    }

    private fun key(r: Row) = Triple(r.metreEpsg, r.lat, r.lon)

    @Test fun `foot zones match PROJ to a millimetre`() {
        assertEquals(936, rows.size)
        assertEquals(104, rows.map { it.footEpsg }.distinct().size)
        var worst = 0.0; var wrongFoot = 0
        for (r in rows) {
            val zone = SpcsZones.byEpsg(r.metreEpsg) ?: throw AssertionError("no zone ${r.metreEpsg}")
            val (em, nm) = zone.projection.forward(r.lat, r.lon)
            val k = r.unit.metresPerUnit
            val d = maxOf(abs(em / k - r.e), abs(nm / k - r.n))
            worst = maxOf(worst, d)
            // The other foot must be clearly wrong, so the test really distinguishes them.
            val other = if (r.unit == LengthUnit.US_SURVEY_FOOT) LengthUnit.INTERNATIONAL_FOOT else LengthUnit.US_SURVEY_FOOT
            if (maxOf(abs(em / other.metresPerUnit - r.e), abs(nm / other.metresPerUnit - r.n)) > 0.01) wrongFoot++
            assertTrue("EPSG ${r.footEpsg} at (${r.lat}, ${r.lon}): ${d} ft", d * k <= 0.001)   // as SpcsZonesTest for metres
        }
        println("SPCS feet worst ${worst} ft over ${rows.size} points")
        assertEquals(rows.size, wrongFoot)
    }
}
