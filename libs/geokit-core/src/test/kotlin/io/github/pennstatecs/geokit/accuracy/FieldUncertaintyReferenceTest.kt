package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.stats.StatsReferenceVectors.close
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pole and stakeout uncertainty against independently derived functions differentiated numerically here
 * (central differences of the geometry itself, not of GeoKit's Jacobians).
 */
class FieldUncertaintyReferenceTest {

    /** Antenna-to-mark offset of a straight pole: length L, tilt t from vertical, azimuth a clockwise from north (radians). */
    private fun pole(l: Double, t: Double, a: Double) = doubleArrayOf(l * sin(t) * sin(a), l * sin(t) * cos(a), l * cos(t))

    /** Numerical J (3×3, columns L, t, a in metres / radians) and J Σ Jᵀ for independent σL (m), σt, σa (degrees). */
    private fun numericPoleCovariance(l: Double, tDeg: Double, aDeg: Double, sl: Double, st: Double, sa: Double): DoubleArray {
        val x = doubleArrayOf(l, Math.toRadians(tDeg), Math.toRadians(aDeg))
        val sig = doubleArrayOf(sl, Math.toRadians(st), Math.toRadians(sa))
        val j = DoubleArray(9)
        for (k in 0..2) {
            val h = if (k == 0) 1e-6 * maxOf(1.0, l) else 1e-6
            val p = x.copyOf().also { it[k] += h }; val m = x.copyOf().also { it[k] -= h }
            val fp = pole(p[0], p[1], p[2]); val fm = pole(m[0], m[1], m[2])
            for (r in 0..2) j[3 * r + k] = (fp[r] - fm[r]) / (2 * h)
        }
        return DoubleArray(9) { idx -> (0..2).sumOf { k -> j[3 * (idx / 3) + k] * sig[k] * sig[k] * j[3 * (idx % 3) + k] } }
    }

    @Test fun `tilted pole covariance matches numerical derivatives of the pole geometry`() {
        for (l in listOf(0.0, 0.1, 2.0, 1e4)) for (t in listOf(0.0, 0.5, 15.0, 45.0, 89.9, 90.0)) for (a in listOf(0.0, 90.0, 225.0, 359.9, 720.0 + 30.0)) {
            val got = PoleUncertainty.tiltedPole(l, t, a, 0.005, 0.5, 3.0).matrix()
            val want = numericPoleCovariance(l, t, a, 0.005, 0.5, 3.0)
            val scale = maxOf(want[0], want[4], want[8], 1e-30)
            for (i in 0..8) close("L=$l t=$t a=$a [$i]", want[i], got[i], 1e-7, 1e-8 * scale)
        }
    }

    @Test fun `degree inputs are converted once and zero tilt removes the azimuth term`() {
        // L = 2 m, upright, 1° tilt error along azimuth 90°: east σ = 2·π/180 m.
        val c = PoleUncertainty.tiltedPole(2.0, 0.0, 90.0, 0.0, 1.0, 0.0)
        close("east", (2 * PI / 180) * (2 * PI / 180), c.xx, 1e-12)
        assertEquals(0.0, c.yy, 1e-20)
        val withAz = PoleUncertainty.tiltedPole(2.0, 0.0, 90.0, 0.01, 1.0, 10.0).matrix()
        val withoutAz = PoleUncertainty.tiltedPole(2.0, 0.0, 90.0, 0.01, 1.0, 0.0).matrix()
        for (i in 0..8) assertEquals("azimuth has no effect at zero tilt [$i]", withoutAz[i], withAz[i], 1e-18)
        // Zero length: only the axial term remains, along the pole direction.
        val z = PoleUncertainty.tiltedPole(0.0, 30.0, 0.0, 0.01, 5.0, 5.0)
        close("zero length up", 1e-4 * cos(Math.toRadians(30.0)) * cos(Math.toRadians(30.0)), z.zz, 1e-12)
        close("zero length north", 1e-4 * 0.25, z.yy, 1e-12)
        assertEquals(0.0, z.xx, 1e-20)
    }

    @Test fun `vertical pole two-axis model and antenna height`() {
        val v = PoleUncertainty.verticalPole(2.0, 0.003, 0.5, 1.5)
        close("east", (2 * Math.toRadians(0.5)).let { it * it }, v.xx, 1e-12)
        close("north", (2 * Math.toRadians(1.5)).let { it * it }, v.yy, 1e-12)
        close("up", 9e-6, v.zz, 1e-12)
        assertEquals(0.0, v.xy, 0.0)
        // Small-angle model agrees with the tilted model's east/north for an upright pole.
        val t = PoleUncertainty.tiltedPole(2.0, 0.0, 90.0, 0.0, 0.5, 0.0)
        close("vs tilted east", t.xx, v.xx, 1e-12)
        close("antenna height", 0.005, PoleUncertainty.antennaHeightSigmaM(0.003, 0.004), 1e-15)
        close("extreme finite", hypot(1e150, 1e150), PoleUncertainty.antennaHeightSigmaM(1e150, 1e150), 1e-15)
    }

    @Test fun `invalid pole inputs are rejected and nothing is inferred`() {
        for (args in listOf(
            doubleArrayOf(-1.0, 10.0, 0.0, 0.0, 0.0, 0.0), doubleArrayOf(2.0, 91.0, 0.0, 0.0, 0.0, 0.0),
            doubleArrayOf(2.0, -1.0, 0.0, 0.0, 0.0, 0.0), doubleArrayOf(2.0, 10.0, Double.NaN, 0.0, 0.0, 0.0),
            doubleArrayOf(2.0, 10.0, 0.0, -0.1, 0.0, 0.0), doubleArrayOf(2.0, 10.0, 0.0, 0.0, Double.POSITIVE_INFINITY, 0.0),
        )) assertThrows(args.joinToString(), IllegalArgumentException::class.java) { PoleUncertainty.tiltedPole(args[0], args[1], args[2], args[3], args[4], args[5]) }
        assertThrows(IllegalArgumentException::class.java) { PoleUncertainty.antennaHeightSigmaM(-0.01, 0.0) }
        // With every sigma zero the model contributes nothing (no receiver tilt accuracy is assumed).
        val none = PoleUncertainty.tiltedPole(2.0, 20.0, 45.0, 0.0, 0.0, 0.0).matrix()
        assertTrue(none.all { it == 0.0 })
    }

    // -------------------------------------------------------------------------------------------- stakeout

    /** Distance and bearing (radians) of (E, N), and their numerical gradients. */
    private fun numeric(e: Double, n: Double, c: HorizontalCovariance): Pair<Double, Double> {
        val h = 1e-6 * hypot(e, n)
        fun d(x: Double, y: Double) = hypot(x, y)
        fun b(x: Double, y: Double) = atan2(x, y)
        val g = doubleArrayOf((d(e + h, n) - d(e - h, n)) / (2 * h), (d(e, n + h) - d(e, n - h)) / (2 * h))
        fun wrap(x: Double) = Math.IEEEremainder(x, 2 * PI)   // atan2 jumps 2π across due south
        val k = doubleArrayOf(wrap(b(e + h, n) - b(e - h, n)) / (2 * h), wrap(b(e, n + h) - b(e, n - h)) / (2 * h))
        fun q(v: DoubleArray) = v[0] * v[0] * c.eastVarianceM2 + 2 * v[0] * v[1] * c.eastNorthCovarianceM2 + v[1] * v[1] * c.northVarianceM2
        return sqrt(q(g)) to sqrt(q(k))
    }

    @Test fun `distance and bearing sigmas match numerical derivatives, with correlation, in every direction`() {
        val covs = listOf(HorizontalCovariance(4e-4, 9e-4, 0.0), HorizontalCovariance(4e-4, 9e-4, 4e-4), HorizontalCovariance(4e-4, 9e-4, -5.9e-4),
            HorizontalCovariance(1e-4, 1e-4, 0.0))
        for (c in covs) for (deg in listOf(0.0, 45.0, 90.0, 135.0, 180.0, 225.0, 270.0, 315.0, 12.3)) for (dist in listOf(0.5, 10.0, 2500.0)) {
            val e = dist * sin(Math.toRadians(deg)); val n = dist * cos(Math.toRadians(deg))
            val r = StakeoutErrorPropagation.local(e, n, c)
            val (sd, sb) = numeric(e, n, c)
            close("d $deg", dist, r.distanceM, 1e-14)
            val bearing = r.bearingDeg!!
            val diff = ((bearing - deg) % 360 + 540) % 360 - 180
            assertTrue("bearing $deg → $bearing", abs(diff) < 1e-9 && bearing >= 0.0 && bearing < 360.0)
            close("σd $deg ${c.eastNorthCovarianceM2}", sd, r.distanceSigmaM!!, 1e-7)
            close("σβ $deg ${c.eastNorthCovarianceM2}", Math.toDegrees(sb), r.bearingSigmaDeg!!, 1e-7)
        }
    }

    private fun abs(x: Double) = kotlin.math.abs(x)

    @Test fun `coincident, near-coincident and zero covariance are explicit`() {
        val c = HorizontalCovariance(4e-4, 9e-4, 1e-4)
        val same = StakeoutErrorPropagation.local(0.0, 0.0, c)
        assertEquals(0.0, same.distanceM, 0.0); assertNull(same.bearingDeg); assertNull(same.distanceSigmaM); assertNull(same.bearingSigmaDeg)
        assertFalse(same.linearizationReliable)
        // 1 mm away with ~2–3 cm errors: defined but flagged unreliable.
        val near = StakeoutErrorPropagation.local(0.001, 0.0, c)
        assertNotNull(near.bearingDeg); assertFalse(near.linearizationReliable)
        // Subnormal separation: the bearing sigma is not finite and is reported as null, not infinity.
        val tiny = StakeoutErrorPropagation.local(1e-320, 0.0, c)
        assertEquals(90.0, tiny.bearingDeg!!, 0.0); assertNull(tiny.bearingSigmaDeg); assertFalse(tiny.linearizationReliable)
        // Zero covariance: zero sigmas, and the linearisation is exact.
        val exact = StakeoutErrorPropagation.local(3.0, 4.0, HorizontalCovariance(0.0, 0.0, 0.0))
        assertEquals(0.0, exact.distanceSigmaM!!, 0.0); assertEquals(0.0, exact.bearingSigmaDeg!!, 0.0); assertTrue(exact.linearizationReliable)
    }

    @Test fun `reliability indicator uses distance over the largest 1-sigma axis`() {
        val c = HorizontalCovariance(1e-2, 1e-2, 0.0)        // 10 cm
        assertTrue(StakeoutErrorPropagation.local(0.5, 0.0, c).linearizationReliable)     // 5σ
        assertFalse(StakeoutErrorPropagation.local(0.499, 0.0, c).linearizationReliable)
        assertTrue(StakeoutErrorPropagation.local(0.2, 0.0, c, minDistanceToSigma = 2.0).linearizationReliable)
        for (bad in listOf(0.0, -1.0, Double.NaN)) assertThrows(IllegalArgumentException::class.java) { StakeoutErrorPropagation.local(1.0, 0.0, c, bad) }
        assertEquals(0.0, StakeoutErrorPropagation.local(-1e-17, 1.0, c).bearingDeg!!, 1e-12)   // never 360
    }
}
