package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

/**
 * Pins [Fresnel.squareError] — the FMA-free exact square-rounding error used in the continued-fraction argument
 * reduction — bit-for-bit to `Math.fma(a, a, -a*a)`. The production code must not call `java.lang.Math.fma`, which is
 * absent on Android below API 30 (this library targets minSdk 24); this test guards that the Dekker two-product
 * substitute stays numerically identical to the FMA it replaced.
 */
class FresnelSquareErrorTest {
    private fun fmaError(a: Double): Double {
        val hi = a * a
        return java.lang.Math.fma(a, a, -hi)
    }

    @Test fun squareErrorEqualsFmaBitForBit() {
        val fixed = doubleArrayOf(
            0.0, 1.0, -1.0, 0.5, 2.0, 3.0, 1.5, 1e4, -1e4, 1234.56789, Math.PI, Math.E,
            0.1, 0.3, 123456.789, 1e-8, 1e8, 7.0 / 3.0, kotlin.math.sqrt(2.0),
        )
        for (a in fixed) {
            val hi = a * a
            assertEquals("squareError($a) must equal Math.fma", fmaError(a), Fresnel.squareError(a, hi), 0.0)
        }
        val rnd = Random(20261204)
        repeat(200_000) {
            // Cover the spiral's working range and well beyond, staying clear of the Veltkamp split-overflow threshold.
            val a = rnd.nextDouble(-1e6, 1e6)
            val hi = a * a
            assertEquals(fmaError(a), Fresnel.squareError(a, hi), 0.0)
        }
    }

    @Test fun squareErrorReconstructsTheExactProduct() {
        // hi + lo recovers a*a to the rounding error: adding lo back lands within half an ULP of the true square.
        val rnd = Random(7)
        repeat(100_000) {
            val a = rnd.nextDouble(-5e3, 5e3)
            val hi = a * a
            val lo = Fresnel.squareError(a, hi)
            // lo is at most half an ULP of hi.
            assertEquals(0.0, lo, Math.ulp(hi))
        }
    }
}
