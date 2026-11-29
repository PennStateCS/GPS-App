package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.stats.StatsReferenceVectors
import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** confidenceEllipsoid against numpy.linalg.eigh and scipy.stats.chi2 (fixture: stats/confidence_ellipsoid.txt). */
class ConfidenceEllipsoidReferenceTest {
    private val ref = StatsReferenceVectors.load("confidence_ellipsoid.txt")
    private val probs = ref.header.getValue("probabilities")
    private val chi2 = ref.header.getValue("chi2_3")

    private fun cov(v: DoubleArray) = CartesianCovariance(v[0], v[1], v[2], v[3], v[4], v[5])

    @Test fun `chi-square(3) quantile matches scipy, including extreme probabilities`() {
        val unit = CartesianCovariance(1.0, 1.0, 1.0, 0.0, 0.0, 0.0)
        for ((i, p) in probs.withIndex()) {
            val a = unit.confidenceEllipsoid(p).semiAxesM()
            close("chi2(3) p=$p", chi2[i], a[0] * a[0], rel = 1e-10)
            assertTrue(a[0] == a[1] && a[1] == a[2])
        }
        for (p in listOf(0.0, 1.0, 1e-7, 1 - 1e-13, Double.NaN)) assertThrows("$p", IllegalArgumentException::class.java) { unit.confidenceEllipsoid(p) }
    }

    @Test fun `semi-axes, eigenpairs and reconstruction match numpy`() {
        val k = chi2[probs.indexOfFirst { it == 0.95 }]
        for (c in ref.cases) {
            val input = c.d("input"); val m = cov(input).matrix()
            val lam = c.d("eigen"); val lmax = lam[0]
            val e = cov(input).confidenceEllipsoid(0.95)
            val axes = e.semiAxesM(); val v = e.directions()
            // Eigenvalues carry an absolute error ~eps·λmax (numpy and GeoKit alike), so compare in variance units.
            for (i in 0..2) close("$c λ$i", lam[i], axes[i] * axes[i] / k, rel = 1e-10, abs = 1e-13 * lmax)
            assertTrue("$c descending", axes[0] >= axes[1] && axes[1] >= axes[2])
            if (lmax == 0.0) {
                assertTrue("$c zero axes", axes.all { it == 0.0 }); continue
            }
            // Orthonormal directions.
            for (i in 0..2) for (j in 0..2) {
                val dot = (0..2).sumOf { v[3 * i + it] * v[3 * j + it] }
                close("$c VVᵀ[$i,$j]", if (i == j) 1.0 else 0.0, dot, 0.0, 1e-13)
            }
            // Eigenpair residuals ‖C v − λ v‖ and reconstruction Σ λ v vᵀ = C.
            for (i in 0..2) {
                val li = axes[i] * axes[i] / k
                for (r in 0..2) {
                    val cv = (0..2).sumOf { m[3 * r + it] * v[3 * i + it] }
                    close("$c residual $i,$r", li * v[3 * i + r], cv, 0.0, 1e-13 * lmax)
                }
            }
            for (r in 0..2) for (s in 0..2) {
                val rec = (0..2).sumOf { i -> axes[i] * axes[i] / k * v[3 * i + r] * v[3 * i + s] }
                close("$c reconstruction $r,$s", m[3 * r + s], rec, 0.0, 1e-13 * lmax)
            }
            // Directions: distinct eigenvalues → same axis as numpy up to sign; repeated → same eigenspace (projector).
            val refV = c.d("directions")
            for (cluster in clusters(lam)) {
                fun projector(vs: DoubleArray) = DoubleArray(9) { idx -> cluster.sumOf { i -> vs[3 * i + idx / 3] * vs[3 * i + idx % 3] } }
                val gap = gapOf(lam, cluster)
                val tol = 1e-13 * lmax / gap.coerceAtLeast(1e-300) + 1e-12
                val a = projector(v); val b = projector(refV)
                for (idx in 0..8) close("$c eigenspace $cluster [$idx]", b[idx], a[idx], 0.0, tol)
            }
        }
    }

    /** Groups indices of (descending) eigenvalues equal within 1e-9·λmax. */
    private fun clusters(lam: DoubleArray): List<List<Int>> {
        val out = mutableListOf(mutableListOf(0))
        for (i in 1..2) if (lam[out.last().last()] - lam[i] <= 1e-9 * lam[0]) out.last() += i else out += mutableListOf(i)
        return out
    }

    private fun gapOf(lam: DoubleArray, cluster: List<Int>): Double =
        (0..2).filter { it !in cluster }.minOfOrNull { j -> cluster.minOf { abs(lam[it] - lam[j]) } } ?: Double.MAX_VALUE

    @Test fun `singular and repeated cases`() {
        val r1 = cov(ref.case("rank_one").d("input")).confidenceEllipsoid(0.5).semiAxesM()
        close("rank one", sqrt(5.0 * chi2[probs.indexOfFirst { it == 0.5 }]), r1[0], 1e-12)
        assertTrue(r1[1] < 1e-6 && r1[2] < 1e-6)
        val iso = cov(ref.case("isotropic").d("input")).confidenceEllipsoid(0.5).semiAxesM()
        assertTrue(iso[0] == iso[1] && iso[1] == iso[2])
    }
}
