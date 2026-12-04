package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class Alignment3DTest {
    private val r = 300.0
    private fun horizontal(): HorizontalAlignment {
        val l1 = HorizontalElement.Line(0.0, 0.0, 100.0, 0.0)
        val s1 = HorizontalElement.Spiral.entry(100.0, 0.0, 90.0, 60.0, r, turnsLeft = true)
        val e1 = s1.end; val b = Math.toRadians(e1.bearingDeg)
        val arc = HorizontalElement.Arc(e1.eastM, e1.northM, e1.eastM - r * cos(b), e1.northM + r * sin(b), 100.0, clockwise = false)
        val e2 = arc.end
        val s2 = HorizontalElement.Spiral.exit(e2.eastM, e2.northM, e2.bearingDeg, 60.0, r, turnsLeft = true)
        val e3 = s2.end; val b3 = Math.toRadians(e3.bearingDeg)
        val l2 = HorizontalElement.Line(e3.eastM, e3.northM, e3.eastM + 200 * sin(b3), e3.northM + 200 * cos(b3))
        return HorizontalAlignment(listOf(l1, s1, arc, s2, l2), startStationM = 1000.0)
    }
    // +3 % to −2 % crest over 120 m at 1200, then −2 % to +1 % sag over 80 m at 1400.
    private val profile = VerticalProfile(listOf(Pvi(1000.0, 350.0), Pvi(1200.0, 356.0, 120.0), Pvi(1400.0, 352.0, 80.0), Pvi(1520.0, 353.2)))
    private val a3 = Alignment3D(horizontal(), profile)

    @Test fun pointsCombinePlanAndProfile() {
        for (st in listOf(1000.0, 1150.0, 1200.0, 1333.3, 1520.0)) {
            val p = a3.pointAt(st)
            val h = a3.horizontal.pointAt(st)
            assertEquals(h.eastM, p.eastM, 0.0); assertEquals(h.northM, p.northM, 0.0)
            assertEquals(profile.elevationAt(st), p.elevationM, 0.0); assertEquals(profile.gradeAt(st), p.grade, 0.0)
            val t = p.tangent(); assertEquals(1.0, sqrt(t[0] * t[0] + t[1] * t[1] + t[2] * t[2]), 1e-15)
        }
        val off = a3.pointAt(1250.0, 3.5, crossSlope = -0.02)
        assertEquals(profile.elevationAt(1250.0) - 0.07, off.elevationM, 1e-12)
        assertThrows(IllegalArgumentException::class.java) { a3.pointAt(999.0) }
    }

    @Test fun tangentMatchesFiniteDifferencesOfThe3dCurve() {
        for (st in listOf(1050.0, 1180.0, 1250.0, 1390.0, 1450.0)) {
            val h = 1e-3; val a = a3.pointAt(st - h); val b = a3.pointAt(st + h)
            val d = doubleArrayOf(b.eastM - a.eastM, b.northM - a.northM, b.elevationM - a.elevationM)
            val n = sqrt(d.sumOf { it * it }); val t = a3.pointAt(st).tangent()
            for (k in 0..2) assertEquals(d[k] / n, t[k], 1e-7)
        }
    }

    @Test fun length3dIsExactAgainstIndependentQuadrature() {
        // Simpson with 200 000 intervals over each break-free interval as the reference.
        val breaks = a3.breakStationsM()
        var ref = 0.0
        for (i in 0 until breaks.size - 1) {
            val a = breaks[i]; val b = breaks[i + 1]; val n = 20_000; val h = (b - a) / n
            fun f(s: Double) = sqrt(1 + profile.gradeAt(s.coerceIn(a + 1e-12, b - 1e-12)).let { it * it })
            var sum = f(a) + f(b); for (k in 1 until n) sum += (if (k % 2 == 1) 4 else 2) * f(a + k * h)
            ref += sum * h / 3
        }
        assertEquals(ref, a3.length3dM(), 1e-9)
        assertTrue(a3.length3dM() > a3.endStationM - a3.startStationM)
        // A level profile gives the plan length.
        val flat = Alignment3D(horizontal(), VerticalProfile(listOf(Pvi(1000.0, 10.0), Pvi(1520.0, 10.0))))
        assertEquals(520.0, flat.length3dM(), 1e-9)
    }

    @Test fun locateReturnsStationOffsetAndVerticalDifference() {
        val rnd = Random(5)
        repeat(30) {
            val st = rnd.nextDouble(1001.0, 1519.0); val off = rnd.nextDouble(-10.0, 10.0); val dz = rnd.nextDouble(-1.0, 1.0)
            val p = a3.pointAt(st, off)
            val loc = a3.locate(p.eastM, p.northM, p.elevationM + dz)
            assertEquals(st, loc.stationM, 1e-6); assertEquals(off, loc.offsetM, 1e-6); assertEquals(dz, loc.verticalDifferenceM!!, 1e-6)
        }
        // Beyond the end: no design elevation, flagged, not an exception.
        val end = a3.horizontal.pointAt(1520.0)
        val b = Math.toRadians(end.bearingDeg)
        val loc = a3.locate(end.eastM + 50 * sin(b), end.northM + 50 * cos(b), 0.0)
        assertTrue(loc.beyondEnd); assertNull(loc.designElevationM); assertNull(loc.verticalDifferenceM)
    }

    @Test fun profileMustLieWithinThePlanStations() {
        assertThrows(IllegalArgumentException::class.java) { Alignment3D(horizontal(), VerticalProfile(listOf(Pvi(900.0, 1.0), Pvi(1100.0, 2.0)))) }
        val partial = Alignment3D(horizontal(), VerticalProfile(listOf(Pvi(1100.0, 1.0), Pvi(1300.0, 2.0))))
        assertEquals(1100.0, partial.startStationM, 0.0); assertEquals(1300.0, partial.endStationM, 0.0)
    }

    @Test fun samplingKeepsBreaksAndMeetsTheChordTolerance() {
        val tol = 0.005
        val pts = a3.sample(maxSpacingM = 20.0, chordToleranceM = tol)
        val stations = pts.map { it.stationM }
        for (b in a3.breakStationsM()) assertTrue("break $b", stations.any { abs(it - b) < 1e-9 })
        for (i in 0 until pts.size - 1) {
            val p = pts[i]; val q = pts[i + 1]
            assertTrue(q.stationM - p.stationM <= 20.0 + 1e-9)
            // Chord-to-curve departure at the midpoint station.
            val m = a3.pointAt((p.stationM + q.stationM) / 2)
            val ex = q.eastM - p.eastM; val ny = q.northM - p.northM; val len = hypot(ex, ny)
            val dist = abs((m.eastM - p.eastM) * ny - (m.northM - p.northM) * ex) / len
            assertTrue("chord error $dist at ${p.stationM}", dist <= tol * 1.0001)
        }
        assertEquals(1000.0, stations.first(), 0.0); assertEquals(1520.0, stations.last(), 0.0)
    }
}
