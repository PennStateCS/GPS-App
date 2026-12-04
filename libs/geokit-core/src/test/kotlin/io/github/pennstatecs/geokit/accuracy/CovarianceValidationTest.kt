package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CovarianceValidationTest {
    /** Q·diag(λ)·Qᵀ for a random rotation Q (3×3), so the spectrum is known independently of the solver. */
    private fun withSpectrum(l0: Double, l1: Double, l2: Double): DoubleArray {
        val q = Rotation3.fromAxisAngle(Vector3(0.3, -1.0, 0.7), 1.234).matrixRowMajor()
        val lam = doubleArrayOf(l0, l1, l2)
        return DoubleArray(9) { k -> (0..2).sumOf { q[(k / 3) * 3 + it] * lam[it] * q[(k % 3) * 3 + it] } }
    }
    private fun status(m: DoubleArray, n: Int) = CovarianceValidation.assess(m, n).status

    @Test fun validMatrices() {
        assertEquals(CovarianceStatus.POSITIVE_DEFINITE, status(doubleArrayOf(4.0, 0.0, 0.0, 9.0), 2))
        assertEquals(CovarianceStatus.POSITIVE_DEFINITE, status(doubleArrayOf(4.0, 5.9, 5.9, 9.0), 2))  // ρ = 0.983
        val rankDeficient = CovarianceValidation.assess(doubleArrayOf(4.0, 6.0, 6.0, 9.0), 2)    // ρ = 1
        assertEquals(CovarianceStatus.POSITIVE_SEMIDEFINITE, rankDeficient.status)
        assertEquals(1, rankDeficient.rank)
        val zero = CovarianceValidation.assess(DoubleArray(16), 4)
        assertEquals(CovarianceStatus.POSITIVE_SEMIDEFINITE, zero.status); assertEquals(0, zero.rank)
        assertEquals(CovarianceStatus.POSITIVE_SEMIDEFINITE, status(withSpectrum(0.0, 2.0, 5.0), 3))
        // Nearly singular but definite: λ_min/λ_max = 1e-9 is above the 1e-12 tolerance.
        assertEquals(CovarianceStatus.POSITIVE_DEFINITE, status(withSpectrum(1e-9, 0.5, 1.0), 3))
    }

    @Test fun nonnegativeDiagonalButIndefiniteIsRejected() {
        // Diagonal is positive and the matrix is symmetric, yet |ρ| > 1: eigenvalues 1 ± 1.5.
        val m = doubleArrayOf(1.0, 1.5, 1.5, 1.0)
        val a = CovarianceValidation.assess(m, 2)
        assertEquals(CovarianceStatus.INDEFINITE, a.status)
        assertEquals(-0.5, a.eigenvalues()!![0], 1e-15)
        assertFalse(a.isValid)
        // Every pairwise correlation is a valid |ρ| ≤ 1, but the 3×3 matrix is still indefinite.
        val pairwiseOk = doubleArrayOf(1.0, -0.9, -0.9, -0.9, 1.0, -0.9, -0.9, -0.9, 1.0)
        assertEquals(CovarianceStatus.INDEFINITE, status(pairwiseOk, 3))
        assertThrows(IllegalArgumentException::class.java) { CovarianceValidation.requireValid(m, 2) }
    }

    @Test fun roundingVersusMaterialNegativeEigenvalues() {
        val rounding = CovarianceValidation.assess(withSpectrum(-1e-14, 1.0, 2.0), 3)
        assertEquals(CovarianceStatus.POSITIVE_SEMIDEFINITE, rounding.status)
        assertTrue(rounding.roundingNegative)
        assertEquals(CovarianceStatus.INDEFINITE, status(withSpectrum(-1e-9, 1.0, 2.0), 3))
        assertEquals(CovarianceStatus.INDEFINITE, status(withSpectrum(-0.1, 1.0, 2.0), 3))
    }

    @Test fun scaleInvariance() {
        for (scale in doubleArrayOf(1e-300, 1e-150, 1e-20, 1.0, 1e20, 1e150, 1e300)) {
            val m = withSpectrum(1e-6, 0.5, 1.0).map { it * scale }.toDoubleArray()
            assertEquals("scale $scale", CovarianceStatus.POSITIVE_DEFINITE, status(m, 3))
            val bad = withSpectrum(-1e-3, 0.5, 1.0).map { it * scale }.toDoubleArray()
            assertEquals("scale $scale", CovarianceStatus.INDEFINITE, status(bad, 3))
        }
    }

    @Test fun malformedInputs() {
        assertEquals(CovarianceStatus.WRONG_DIMENSION, status(DoubleArray(8), 3))
        assertEquals(CovarianceStatus.NON_FINITE, status(doubleArrayOf(1.0, Double.NaN, Double.NaN, 1.0), 2))
        assertEquals(CovarianceStatus.NON_FINITE, status(doubleArrayOf(Double.POSITIVE_INFINITY, 0.0, 0.0, 1.0), 2))
        assertEquals(CovarianceStatus.NOT_SYMMETRIC, status(doubleArrayOf(1.0, 0.2, 0.1, 1.0), 2))
        // Rounding-level asymmetry is accepted.
        assertEquals(CovarianceStatus.POSITIVE_DEFINITE, status(doubleArrayOf(1.0, 0.2, 0.2 + 1e-17, 1.0), 2))
        assertThrows(IllegalArgumentException::class.java) { CovarianceValidation.assess(DoubleArray(4), 0) }
        assertThrows(IllegalArgumentException::class.java) { CovarianceValidation.assess(DoubleArray(4), 2, -1.0) }
    }

    @Test fun clampRoundingNegativeZeroesOnlyRoundingLevelEigenvalues() {
        val m = doubleArrayOf(4.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, -1e-13)
        val c = CovarianceValidation.clampRoundingNegative(m, 3)
        assertEquals(4.0, c[0], 0.0); assertEquals(1.0, c[4], 1e-15); assertEquals(0.0, c[8], 0.0)
        assertFalse(CovarianceValidation.assess(c, 3).roundingNegative)
        val pd = doubleArrayOf(2.0, 0.5, 0.5, 1.0)
        assertArrayEquals(pd, CovarianceValidation.clampRoundingNegative(pd, 2), 0.0)
        // A material violation is still rejected, never clamped.
        assertThrows(IllegalArgumentException::class.java) { CovarianceValidation.clampRoundingNegative(doubleArrayOf(1.0, 0.0, 0.0, -1e-3), 2) }
    }
}
