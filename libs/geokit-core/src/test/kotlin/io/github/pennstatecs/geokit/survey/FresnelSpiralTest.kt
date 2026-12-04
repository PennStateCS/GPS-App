package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class FresnelTest {
    /** Independent reference: composite Simpson on [0, x] with n intervals. */
    private fun simpson(x: Double, n: Int, f: (Double) -> Double): Double {
        val h = x / n; var s = f(0.0) + f(x)
        for (i in 1 until n) s += (if (i % 2 == 1) 4 else 2) * f(i * h)
        return s * h / 3
    }

    @Test fun matchesPublishedValues() {
        // C(1), S(1) to 16 digits; C(0.5), S(0.5), C(2), S(2) to 10 (Abramowitz & Stegun table 7.7).
        val (c1, s1) = Fresnel.cs(1.0)
        assertEquals(0.7798934003768228, c1, 2e-15); assertEquals(0.4382591473903548, s1, 2e-15)
        val (ch, sh) = Fresnel.cs(0.5)
        assertEquals(0.4923442258, ch, 1e-10); assertEquals(0.0647324328, sh, 1e-10)
        val (c2, s2) = Fresnel.cs(2.0)
        assertEquals(0.4882534061, c2, 1e-10); assertEquals(0.3434156784, s2, 1e-10)
        assertEquals(0.0, Fresnel.cs(0.0).first, 0.0)
        val (cn, sn) = Fresnel.cs(-1.0); assertEquals(-c1, cn, 0.0); assertEquals(-s1, sn, 0.0)
    }

    @Test fun matchesIndependentQuadratureAcrossBothBranches() {
        for (x in listOf(0.1, 0.7, 1.2, 1.49, 1.5, 1.51, 2.3, 3.7, 5.0, 6.0)) {
            val n = 200_000
            val c = simpson(x, n) { cos(PI * it * it / 2) }; val s = simpson(x, n) { sin(PI * it * it / 2) }
            val (fc, fs) = Fresnel.cs(x)
            assertEquals("C($x)", c, fc, 2e-13); assertEquals("S($x)", s, fs, 2e-13)
        }
    }

    @Test fun matchesTheExactAsymptoticForLargeArguments() {
        // x = 1000.5: x² = 1001000.25 exactly, so πx²/2 ≡ π/8 (mod 2π). C = ½ + f sin − g cos, S = ½ − f cos − g sin with
        // f = 1/(πx)·(1 − 3/(πx²)²), g = 1/(π²x³)·(1 − 15/(πx²)²); omitted terms < 1e-20.
        val x = 1000.5; val f = 1 / (PI * x) * (1 - 3 / (PI * x * x * PI * x * x)); val g = 1 / (PI * PI * x * x * x)
        val ph = PI / 8
        val (c, s) = Fresnel.cs(x)
        assertEquals(0.5 + f * sin(ph) - g * cos(ph), c, 2e-15); assertEquals(0.5 - f * cos(ph) - g * sin(ph), s, 2e-15)
    }

    @Test fun derivativeIsTheIntegrand() {
        for (x in listOf(0.3, 1.4999, 1.5001, 4.2, 12.5)) {
            val h = 1e-5
            val d = (Fresnel.cs(x + h).first - Fresnel.cs(x - h).first) / (2 * h)
            // Central-difference truncation h²/6·|f‴| with |f‴| ≤ (πx)³ (+ lower-order terms).
            assertEquals(cos(PI * x * x / 2), d, 1e-9 + h * h / 6 * Math.pow(PI * x + 1, 3.0))
        }
    }
}

class SpiralTest {
    /** Independent reference: Romberg integration of exp(iθ(t)) on [0, s] in the start frame. */
    private fun romberg(s: Double, k0: Double, k1: Double, len: Double): Pair<Double, Double> {
        val a = (k1 - k0) / (2 * len)
        fun f(t: Double, re: Boolean) = (k0 * t + a * t * t).let { if (re) cos(it) else sin(it) }
        fun integrate(re: Boolean): Double {
            val r = ArrayList<DoubleArray>()
            var n = 1; var h = s
            r += doubleArrayOf(h / 2 * (f(0.0, re) + f(s, re)))
            for (i in 1..22) {
                n *= 2; h /= 2
                var sum = 0.0; for (k in 1 until n step 2) sum += f(k * h, re)
                val row = DoubleArray(i + 1); row[0] = r[i - 1][0] / 2 + h * sum
                for (j in 1..i) row[j] = row[j - 1] + (row[j - 1] - r[i - 1][j - 1]) / (Math.pow(4.0, j.toDouble()) - 1)
                r += row
                if (i > 5 && abs(row[i] - r[i - 1][i - 1]) < 1e-13 * maxOf(1.0, s)) return row[i]
            }
            return r.last().last()
        }
        return integrate(true) to integrate(false)
    }

    /** Spiral starting at the origin heading east (bearing 90°): local x = east, y = north. */
    private fun sp(len: Double, k0: Double, k1: Double) = HorizontalElement.Spiral(0.0, 0.0, 90.0, len, k0, k1)

    @Test fun entrySpiralMatchesTheClothoidSeries() {
        val len = 100.0; val r = 500.0; val a2 = r * len
        val s = sp(len, 0.0, 1 / r)
        for (t in listOf(10.0, 50.0, 100.0)) {
            // Series through the terms above 10⁻¹² m at s = L (next x term s¹⁷/(175472640·A¹⁶) ≈ 4·10⁻¹³ m).
            val x = t - Math.pow(t, 5.0) / (40 * a2 * a2) + Math.pow(t, 9.0) / (3456 * Math.pow(a2, 4.0)) - Math.pow(t, 13.0) / (599040 * Math.pow(a2, 6.0))
            val y = t * t * t / (6 * a2) - Math.pow(t, 7.0) / (336 * Math.pow(a2, 3.0)) + Math.pow(t, 11.0) / (42240 * Math.pow(a2, 5.0)) -
                Math.pow(t, 15.0) / (9676800 * Math.pow(a2, 7.0))
            val p = s.pointAt(t)
            assertEquals(x, p.eastM, 1e-10); assertEquals(y, p.northM, 1e-10)
        }
        // Heading at the end: θ = L/(2R) to the left of east.
        assertEquals(90.0 - Math.toDegrees(len / (2 * r)), s.end.bearingDeg, 1e-12)
        assertEquals(1 / r, s.end.curvature, 1e-15); assertEquals(len / (2 * r), s.deflectionRad, 1e-15)
    }

    @Test fun everyEvaluationBranchMatchesIndependentQuadrature() {
        val cases = listOf(
            Triple(100.0, 0.0, 1 / 300.0),          // entry spiral (Fresnel)
            Triple(80.0, -1 / 250.0, 0.0),          // right-hand exit spiral (Fresnel)
            Triple(60.0, 1 / 400.0, 1 / 150.0),     // partial spiral (Fresnel)
            Triple(120.0, -0.01, 0.012),            // reversal through zero curvature (Fresnel)
            Triple(50.0, 1 / 200.0, (1 / 200.0) * (1 + 1e-13)), // constant-curvature limit
            Triple(100.0, 0.5, 0.5001),             // slight change on a tight curve (Gauss–Legendre)
            Triple(10_000.0, 1e-5, 3e-5),           // long, gentle (Fresnel)
            Triple(30.0, 0.0, 1.0),                 // tightest supported
        )
        for ((len, k0, k1) in cases) {
            val s = sp(len, k0, k1)
            for (f in listOf(0.13, 0.5, 1.0)) {
                val t = len * f
                val (x, y) = romberg(t, k0, k1, len)
                val p = s.pointAt(t)
                assertTrue("L=$len κ=$k0→$k1 s=$t: error ${hypot(p.eastM - x, p.northM - y)}", hypot(p.eastM - x, p.northM - y) < 1e-9)
            }
        }
    }

    @Test fun tangentIsTheDerivativeOfPosition() {
        val s = HorizontalElement.Spiral(500_000.0, 4_400_000.0, 37.0, 150.0, -1 / 600.0, 1 / 180.0)
        val r = Random(1)
        repeat(20) {
            // h = 1 cm: coordinate rounding at 4.4·10⁶ m (≈10⁻⁹ m) then costs ≈5·10⁻⁸ rad; chord-vs-tangent error ≈ κ′h²/6 is smaller.
            val t = r.nextDouble(1.0, 149.0); val h = 1e-2
            val a = s.pointAt(t - h); val b = s.pointAt(t + h); val p = s.pointAt(t)
            val br = Math.toDegrees(kotlin.math.atan2(b.eastM - a.eastM, b.northM - a.northM)).let { if (it < 0) it + 360 else it }
            assertEquals(p.bearingDeg, br, 1e-5)
            assertEquals(1.0, hypot(b.eastM - a.eastM, b.northM - a.northM) / (2 * h), 1e-6) // unit speed: arc length
        }
    }

    @Test fun projectionInvertsPointAtWithOffsets() {
        val s = HorizontalElement.Spiral(1000.0, 2000.0, 15.0, 200.0, 0.0, -1 / 120.0)
        val r = Random(2)
        repeat(50) {
            val t = r.nextDouble(0.5, 199.5); val o = r.nextDouble(-20.0, 20.0)
            val p = s.pointAt(t, o)
            val pr = s.project(p.eastM, p.northM)
            assertEquals(t, pr.along, 1e-7); assertEquals(o, pr.offset, 1e-7); assertTrue(pr.interior)
        }
    }

    @Test fun lineSpiralArcSpiralLineIsAContinuousAlignment() {
        val r = 300.0; val ls = 60.0; val la = 100.0
        val l1 = HorizontalElement.Line(0.0, 0.0, 100.0, 0.0)
        val s1 = HorizontalElement.Spiral.entry(100.0, 0.0, 90.0, ls, r, turnsLeft = true)
        val e1 = s1.end
        // Arc centre is R to the left of the spiral end.
        val b = Math.toRadians(e1.bearingDeg)
        val arc = HorizontalElement.Arc(e1.eastM, e1.northM, e1.eastM - r * cos(b), e1.northM + r * sin(b), la, clockwise = false)
        val e2 = arc.end
        val s2 = HorizontalElement.Spiral.exit(e2.eastM, e2.northM, e2.bearingDeg, ls, r, turnsLeft = true)
        val e3 = s2.end; val b3 = Math.toRadians(e3.bearingDeg)
        val l2 = HorizontalElement.Line(e3.eastM, e3.northM, e3.eastM + 200 * sin(b3), e3.northM + 200 * cos(b3))
        val al = HorizontalAlignment(listOf(l1, s1, arc, s2, l2), startStationM = 1000.0)
        assertTrue(al.discontinuities.toString(), al.isContinuous)
        // Total deflection: spirals contribute L/(2R) each, the arc L/R.
        val expected = Math.toDegrees(2 * ls / (2 * r) + la / r)
        assertEquals((90.0 - expected + 360) % 360, l2.start.bearingDeg, 1e-9)
        val rnd = Random(3)
        repeat(40) {
            val st = rnd.nextDouble(1000.0, al.endStationM); val off = rnd.nextDouble(-15.0, 15.0)
            val p = al.pointAt(st, off)
            val so = al.stationOffset(p.eastM, p.northM)
            assertEquals(st, so.stationM, 1e-6); assertEquals(off, so.offsetM, 1e-6)
        }
    }
}
