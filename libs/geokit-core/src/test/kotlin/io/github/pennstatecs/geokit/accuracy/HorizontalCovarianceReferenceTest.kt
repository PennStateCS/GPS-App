package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.stats.StatsReferenceVectors
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** HorizontalCovariance against numpy.linalg.eigh and scipy.stats.chi2 (fixture: stats/horizontal_covariance.txt). */
class HorizontalCovarianceReferenceTest {
    private val ref = StatsReferenceVectors.load("horizontal_covariance.txt")
    private val probs = ref.header.getValue("probabilities")

    @Test fun `ellipse scale factor equals the scipy chi-square(2) quantile`() {
        val c = ref.case("circular")
        val unit = HorizontalCovariance(1.0, 1.0, 0.0)
        for ((i, p) in probs.withIndex()) {
            val e = unit.confidenceEllipse(p)
            close("chi2(2) p=$p", c.d("chi2")[i], e.semiMajorM * e.semiMajorM, rel = 1e-13)
        }
    }

    @Test fun `DRMS, axes and bearing match numpy for every valid case`() {
        for (c in ref.cases.filterNot { it.rejects }) {
            val (e, n, x) = c.d("input")
            val cov = HorizontalCovariance(e, n, x)
            close("$c drms", c.scalar("drms"), cov.radialRmsM(), rel = 1e-14)
            val (lmax, lmin) = c.d("eigen")
            for ((i, p) in probs.withIndex()) {
                val ell = cov.confidenceEllipse(p)
                val major = c.d("semi_major")[i]
                close("$c major p=$p", major, ell.semiMajorM, rel = 1e-12)
                // numpy's smallest eigenvalue carries an absolute error ~eps·λmax, i.e. ~1e-8·major on the axis;
                // GeoKit's determinant form is more accurate there, so compare within that bound.
                close("$c minor p=$p", c.d("semi_minor")[i], ell.semiMinorM, rel = 1e-12, abs = 1e-7 * major)
                assertTrue("$c minor ≤ major", ell.semiMinorM <= ell.semiMajorM)
            }
            val bearing = cov.confidenceEllipse(0.95).majorBearingDeg
            val expected = c.scalarOrNull("bearing")
            if (expected == null) {
                assertNull("$c: repeated eigenvalues have no unique bearing", bearing)
            } else {
                assertNotNull("$c bearing", bearing)
                // Eigenvector sign ambiguity: bearings are axes, compared modulo 180°.
                val d = ((bearing!! - expected) % 180.0 + 180.0) % 180.0
                assertTrue("$c bearing $bearing vs $expected", minOf(d, 180.0 - d) <= 1e-9)
                assertTrue("$c bearing range", bearing >= 0.0 && bearing < 180.0)
                // The reported bearing is the major eigenvector: C v = λmax v (v = east sin B, north cos B).
                val ve = sin(Math.toRadians(bearing)); val vn = cos(Math.toRadians(bearing))
                val scale = maxOf(e, n)
                close("$c eigen east", lmax * ve / scale, (e * ve + x * vn) / scale, rel = 0.0, abs = 1e-12)
                close("$c eigen north", lmax * vn / scale, (x * ve + n * vn) / scale, rel = 0.0, abs = 1e-12)
            }
            assertTrue("$c eigen order", lmin <= lmax)
        }
    }

    @Test fun `bearing convention is clockwise from north`() {
        assertEquals(0.0, HorizontalCovariance(1.0, 4.0, 0.0).confidenceEllipse(0.5).majorBearingDeg!!, 0.0)
        assertEquals(90.0, HorizontalCovariance(4.0, 1.0, 0.0).confidenceEllipse(0.5).majorBearingDeg!!, 1e-12)
        assertEquals(45.0, HorizontalCovariance(2.0, 2.0, 1.0).confidenceEllipse(0.5).majorBearingDeg!!, 1e-12)   // NE–SW
        assertEquals(135.0, HorizontalCovariance(2.0, 2.0, -1.0).confidenceEllipse(0.5).majorBearingDeg!!, 1e-12) // SE–NW
    }

    @Test fun `zero and rank-one covariance`() {
        val zero = HorizontalCovariance(0.0, 0.0, 0.0).confidenceEllipse(0.95)
        assertEquals(0.0, zero.semiMajorM, 0.0); assertEquals(0.0, zero.semiMinorM, 0.0); assertNull(zero.majorBearingDeg)
        val r1 = HorizontalCovariance(4.0, 1.0, 2.0).confidenceEllipse(0.95)
        assertEquals(0.0, r1.semiMinorM, 1e-12)
        close("rank one major", sqrt(5.0 * -2.0 * kotlin.math.ln(0.05)), r1.semiMajorM, rel = 1e-14)
    }

    @Test fun `invalid covariances and probabilities are rejected`() {
        for (c in ref.cases.filter { it.rejects }) {
            val (e, n, x) = c.d("input")
            assertThrows("$c", IllegalArgumentException::class.java) { HorizontalCovariance(e, n, x) }
        }
        val ok = HorizontalCovariance(1.0, 1.0, 0.0)
        for (p in listOf(0.0, 1.0, -0.1, Double.NaN)) assertThrows("$p", IllegalArgumentException::class.java) { ok.confidenceEllipse(p) }
        assertTrue(abs(ok.confidenceEllipse(1 - 1e-12).semiMajorM - sqrt(-2.0 * kotlin.math.ln(1e-12))) < 1e-3)
    }
}
