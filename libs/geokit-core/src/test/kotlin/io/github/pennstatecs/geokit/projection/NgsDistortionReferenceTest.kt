package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.crs.CrsCatalogCsv
import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.crs.CrsRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Point scale, combined factor and meridian convergence against the NGS SPCS2022 example coordinates
 * (src/test/resources/crs/spcs2022/ngs_example_coordinates.csv; provenance and source hash in its header). That file
 * was obtained by earlier work; it was NOT re-downloaded in this iteration. NGS rounds k and the combined factor to
 * 10⁻⁹ (±5 × 10⁻¹⁰) and convergence to 0.01″ (±0.005″). h is the NGS point's ellipsoid height.
 *
 * Observed (2026-12-04): convergence agrees within 0.0050″ at all 953 points, which also confirms the sign convention.
 * Point scale agrees within 5.4 × 10⁻¹⁰ at 952 points; zone 492020 (TM, k ≈ 1.00038, about 370 km from its central
 * meridian) differs by 2.0 × 10⁻⁹ (0.002 ppm). [NgsPointScaleSeriesTest] shows the NGS values for all TM points are
 * consistent with a point-scale series truncated after the A⁴ term, whose omitted term is −2.0 × 10⁻⁹ only there.
 * The tests pin that distribution rather than widening every row to the outlier's level.
 */
class NgsDistortionReferenceTest {
    private val byCode = CrsCatalogCsv.fromClasspath(CrsRegistry.SPCS2022_RESOURCE, CrsCatalogId.SPCS2022).entries.associateBy { it.zoneCode!! }
    private val rows = File("src/test/resources/crs/spcs2022/ngs_example_coordinates.csv").readLines()
        .filter { it.isNotBlank() && !it.startsWith("#") }.drop(1).map { CrsCatalogCsv.splitCsv(it)!! }

    private fun dms(s: String): Double {
        val m = Regex("""([+ -])(\d+)°(\d+)'([\d.]+)"""").find(s)!!.groupValues
        return (if (m[1] == "-") -1 else 1) * (m[2].toDouble() + m[3].toDouble() / 60 + m[4].toDouble() / 3600)
    }

    private class Diff(val code: String, val k: Double, val cf: Double, val gammaArcsec: Double)

    private val diffs by lazy {
        rows.map { r ->
            val d = byCode.getValue(r[0]); val proj = d.method!!.create(d.parameters)
            val lat = r[2].toDouble(); val lon = r[3].toDouble()
            val dist = ProjectionDistortion.at(proj, lat, lon)
            Diff(r[0], dist.pointScale - r[7].toDouble(), GridGroundScale.at(proj, lat, lon, r[4].toDouble()).combinedFactor - r[8].toDouble(),
                (dist.convergenceDeg - dms(r[9])) * 3600)
        }
    }

    @Test fun `convergence matches NGS at every example point`() {
        assertEquals(953, diffs.size)
        for (d in diffs) assertTrue("${d.code}: γ off by ${d.gammaArcsec}″", abs(d.gammaArcsec) <= 0.0051)
    }

    @Test fun `point scale and combined factor match NGS to rounding except one recorded zone`() {
        val roundingPlusMethod = 6e-10   // 5e-10 NGS rounding + 1e-10 central-difference error
        val overK = diffs.filter { abs(it.k) > roundingPlusMethod }; val overCf = diffs.filter { abs(it.cf) > roundingPlusMethod }
        assertEquals(listOf("492020"), overK.map { it.code }); assertEquals(listOf("492020"), overCf.map { it.code })
        for (d in diffs) { assertTrue(d.code, abs(d.k) <= 2.1e-9); assertTrue(d.code, abs(d.cf) <= 2.6e-9) }
        println("NGS k: worst ${diffs.maxOf { abs(it.k) }}; CF: worst ${diffs.maxOf { abs(it.cf) }}; γ: worst ${diffs.maxOf { abs(it.gammaArcsec) }}″")
    }
}
