package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.crs.CrsCatalogCsv
import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.crs.CrsRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tan

/**
 * Explains the one point-scale outlier recorded in [NgsDistortionReferenceTest] (zone 492020, Utah Brighton–Alta).
 *
 * The NGS example point scale for every SPCS2022 Transverse Mercator point (423) is reproduced to its 10⁻⁹ rounding by
 * the classical series k = k₀[1 + (1+C)A²/2 + (5 − 4T + 42C + 13C² − 28e′²)A⁴/24] (Snyder 1987, eq. 8-11) TRUNCATED
 * after the A⁴ term. Including the A⁶ term (as the full series does), or computing k exactly, leaves the other points
 * unchanged at that rounding but moves 492020 by about −2.0 × 10⁻⁹, because that point is ~370 km from its central
 * meridian (A ≈ 0.058 rad), where the omitted term reaches 2 × 10⁻⁹.
 *
 * An independent 40-digit evaluation (6th-order Krüger series differentiated numerically, done while preparing this
 * test, not run here) gives k = 1.000379816026 at the NGS Alta point (PROJ 9.8.1 agrees to 1e-11);
 * this library gives it within 1e-11; NGS lists 1.000379818. The published value is therefore CONSISTENT WITH a truncated series; NGS has not been asked
 * and its implementation was not inspected. The library is not changed to match it.
 */
class NgsPointScaleSeriesTest {
    private val byCode = CrsCatalogCsv.fromClasspath(CrsRegistry.SPCS2022_RESOURCE, CrsCatalogId.SPCS2022).entries.associateBy { it.zoneCode!! }
    private val rows = File("src/test/resources/crs/spcs2022/ngs_example_coordinates.csv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).map { CrsCatalogCsv.splitCsv(it)!! }

    private val a = 6378137.0; private val f = 1 / 298.257222101; private val e2 = f * (2 - f); private val ep2 = e2 / (1 - e2)

    private fun series(k0: Double, latDeg: Double, dLonDeg: Double, withA6: Boolean): Double {
        val phi = Math.toRadians(latDeg); val t = tan(phi) * tan(phi); val c = ep2 * cos(phi) * cos(phi); val aa = Math.toRadians(dLonDeg) * cos(phi)
        var k = 1 + (1 + c) * aa * aa / 2 + (5 - 4 * t + 42 * c + 13 * c * c - 28 * ep2) * Math.pow(aa, 4.0) / 24
        if (withA6) k += (61 - 148 * t + 16 * t * t) * Math.pow(aa, 6.0) / 720
        return k0 * k
    }

    @Test fun `NGS transverse Mercator point scales match the series truncated after A4`() {
        var n = 0; val missA4 = ArrayList<String>(); val missA6 = ArrayList<String>(); val missLib = ArrayList<String>()
        for (r in rows) {
            val d = byCode.getValue(r[0])
            if (d.method != ProjectionMethod.TRANSVERSE_MERCATOR) continue
            n++
            val lat = r[2].toDouble(); val lon = r[3].toDouble(); val ngs = r[7].toDouble()
            val k0 = d.parameters.getValue("k_0"); val dl = lon - d.parameters.getValue("lon_0")
            val tol = 5.5e-10   // NGS rounding to 1e-9 plus margin for the series' own rounding
            if (abs(series(k0, lat, dl, false) - ngs) > tol) missA4 += r[0]
            if (abs(series(k0, lat, dl, true) - ngs) > tol) missA6 += r[0]
            val lib = ProjectionDistortion.at(d.method!!.create(d.parameters), lat, lon).pointScale
            if (abs(lib - ngs) > 6e-10) missLib += r[0]
            if (r[0] == "492020") assertEquals(1.000379816026, lib, 1e-10)   // the 40-digit reference; 1e-10 is the documented central-difference error (observed 6.5e-12)
        }
        assertEquals(423, n)
        assertTrue("A4 misses $missA4", missA4.isEmpty())
        assertEquals(listOf("492020"), missA6); assertEquals(listOf("492020"), missLib)
    }
}
