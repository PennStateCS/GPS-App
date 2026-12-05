package io.github.pennstatecs.geokit.survey

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fresnel integrals C(x) = ∫₀ˣ cos(πt²/2) dt and S(x) = ∫₀ˣ sin(πt²/2) dt (the normalised convention; C, S → ½ as
 * x → ∞; both odd).
 *
 * Method (as in the classical power-series / continued-fraction scheme): for |x| < 1.5 the power series, summed until
 * the term falls below 10⁻¹⁶ of the sum; otherwise the complex continued fraction for erfc evaluated by the modified
 * Lentz algorithm, from C + iS = ½(1 + i)·[1 − erfc(½√π(1 − i)x)]. Absolute error ≤ 2·10⁻¹⁵ over the tested range
 * (|x| ≤ 10⁴), verified against independent Gauss–Legendre quadrature and published values; see FresnelTest.
 */
public object Fresnel {
    private const val EPS = 1e-16
    private const val CF_EPS = 1e-15
    private const val FPMIN = 1e-300
    private const val MAXIT = 1000
    private const val XMIN = 1.5

    /** Veltkamp split factor 2²⁷ + 1 for Dekker's two-product, used to square exactly without a hardware FMA. */
    private const val SPLIT = 134217729.0

    /** (C(x), S(x)). */
    public fun cs(x: Double): Pair<Double, Double> {
        require(x.isFinite()) { "x must be finite" }
        val ax = abs(x)
        val (c, s) = when {
            ax < kotlin.math.sqrt(FPMIN) -> ax to 0.0
            ax <= XMIN -> series(ax)
            else -> continuedFraction(ax)
        }
        return if (x < 0) -c to -s else c to s
    }

    private fun series(ax: Double): Pair<Double, Double> {
        var sum = 0.0; var sums = 0.0; var sumc = ax
        var sign = 1.0; val fact = PI / 2 * ax * ax
        var odd = true; var term = ax; var n = 3
        var k = 1
        while (k <= MAXIT) {
            term *= fact / k
            sum += sign * term / n
            val test = abs(sum) * EPS
            if (odd) { sign = -sign; sums = sum; sum = sumc } else { sumc = sum; sum = sums }
            if (term < test) break
            odd = !odd; n += 2; k++
        }
        check(k <= MAXIT) { "Fresnel series did not converge" }
        return sumc to sums
    }

    private fun continuedFraction(ax: Double): Pair<Double, Double> {
        val pix2 = PI * ax * ax
        // b = 1 − i·πx², complex arithmetic by hand.
        var bR = 1.0; var bI = -pix2
        var cR = 1.0 / FPMIN; var cI = 0.0
        var dR: Double; var dI: Double
        run { val den = bR * bR + bI * bI; dR = bR / den; dI = -bI / den }
        var hR = dR; var hI = dI
        var n = -1
        var k = 2
        while (k <= MAXIT) {
            n += 2
            val a = -(n * (n + 1)).toDouble()
            bR += 4.0
            // d = 1 / (a·d + b)
            var tR = a * dR + bR; var tI = a * dI + bI
            var den = tR * tR + tI * tI; dR = tR / den; dI = -tI / den
            // c = b + a / c
            den = cR * cR + cI * cI
            cR = bR + a * cR / den; cI = bI - a * cI / den
            // del = c·d
            val delR = cR * dR - cI * dI; val delI = cR * dI + cI * dR
            tR = hR * delR - hI * delI; tI = hR * delI + hI * delR
            hR = tR; hI = tI
            if (abs(delR - 1.0) + abs(delI) < CF_EPS) break
            k++
        }
        check(k <= MAXIT) { "Fresnel continued fraction did not converge" }
        // h = h·(ax, −ax)
        val hhR = hR * ax + hI * ax; val hhI = -hR * ax + hI * ax
        // cs = (½(1+i))·(1 − (cos(πx²/2) + i sin(πx²/2))·h)
        // πx²/2 reduced exactly: x² = hi + lo (lo the exact rounding error of the square), and π/2·4 = 2π, so only
        // (hi mod 4) + lo matters.
        val hi = ax * ax; val lo = squareError(ax, hi)
        val half = PI / 2 * ((hi % 4.0) + lo)
        val ccR = cos(half); val ccI = sin(half)
        val pR = ccR * hhR - ccI * hhI; val pI = ccR * hhI + ccI * hhR
        val qR = 1.0 - pR; val qI = -pI
        return (0.5 * (qR - qI)) to (0.5 * (qR + qI))
    }

    /**
     * The exact rounding error of [hi] = fl(a·a): a·a = hi + lo to full double precision. Dekker's two-product via a
     * Veltkamp split, used instead of a fused multiply-add — `java.lang.Math.fma` is on Android only from API 30 and
     * this library targets minSdk 24, so `fma` would throw `NoSuchMethodError` on API 24–29. The result equals
     * `Math.fma(a, a, -hi)` to the last bit for every finite [a] with |a| below the ≈1.3·10³⁰⁰ split-overflow
     * threshold, far above the spiral parameters used here.
     */
    internal fun squareError(a: Double, hi: Double): Double {
        val c = SPLIT * a
        val aHi = c - (c - a)
        val aLo = a - aHi
        return ((aHi * aHi - hi) + 2.0 * aHi * aLo) + aLo * aLo
    }
}
