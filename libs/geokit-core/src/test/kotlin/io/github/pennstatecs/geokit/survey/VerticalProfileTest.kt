package io.github.pennstatecs.geokit.survey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class VerticalProfileTest {
    // +2 % to −2 % crest with a 100 m curve at station 200, then a sag to +1 % with an 80 m curve at 400.
    private val profile = VerticalProfile(listOf(Pvi(0.0, 100.0), Pvi(200.0, 104.0, 100.0), Pvi(400.0, 100.0, 80.0), Pvi(600.0, 102.0)))

    @Test fun crestCurveMatchesClosedForm() {
        val crest = profile.curves[0]
        assertEquals(VerticalCurveKind.CREST, crest.kind)
        assertEquals(150.0, crest.bvcStationM, 0.0); assertEquals(250.0, crest.evcStationM, 0.0)
        assertEquals(103.0, profile.elevationAt(150.0), 1e-12); assertEquals(103.0, profile.elevationAt(250.0), 1e-12)
        // High point: x = −g₁L/(g₂ − g₁) = 50 m after BVC; E = 103 + 0.02·50 − 0.04·50²/200 = 103.5.
        assertEquals(200.0, crest.turningStationM!!, 1e-12); assertEquals(103.5, crest.turningElevationM!!, 1e-12)
        assertEquals(103.5, profile.elevationAt(200.0), 1e-12)
        assertEquals(25.0, crest.kValue!!, 1e-12)
        // Grade is continuous at BVC and EVC and linear through the curve.
        assertEquals(0.02, profile.gradeAt(150.0), 1e-15); assertEquals(0.0, profile.gradeAt(200.0), 1e-15); assertEquals(-0.02, profile.gradeAt(250.0), 1e-15)
        assertEquals(102.0, profile.elevationAt(100.0), 1e-12)
    }

    @Test fun sagCurveAndExtremes() {
        val sag = profile.curves[1]
        assertEquals(VerticalCurveKind.SAG, sag.kind)
        // g₁ = −0.02, g₂ = +0.01, L = 80: low point x = 0.02·80/0.03 = 53.33 m after BVC (station 360).
        assertEquals(360.0 + 160.0 / 3, sag.turningStationM!!, 1e-9)
        val eBvc = 100.0 + 0.02 * 40
        val x = 160.0 / 3
        assertEquals(eBvc - 0.02 * x + 0.03 * x * x / 160, sag.turningElevationM!!, 1e-12)
        val (high, low) = profile.extremes()
        assertEquals(200.0, high.first, 1e-12); assertEquals(103.5, high.second, 1e-12)
        // The sag's low point (100.27 m) is above the start elevation, so the profile minimum is at station 0.
        assertEquals(0.0, low.first, 0.0); assertEquals(100.0, low.second, 0.0)
        assertEquals(100.2667, sag.turningElevationM!!, 1e-4)
        assertEquals(0.25, profile.deviation(200.0, 103.75), 1e-12)
    }

    @Test fun turningPointOffTheCurveAndValidation() {
        // +4 % to +1 %: crest, but the grade never reaches zero.
        val p = VerticalProfile(listOf(Pvi(0.0, 0.0), Pvi(100.0, 4.0, 40.0), Pvi(200.0, 5.0)))
        assertNull(p.curves[0].turningStationM)
        assertThrows(IllegalArgumentException::class.java) { p.elevationAt(-1.0) }
        assertThrows(IllegalArgumentException::class.java) { VerticalProfile(listOf(Pvi(0.0, 0.0), Pvi(0.0, 1.0))) }
        assertThrows(IllegalArgumentException::class.java) { VerticalProfile(listOf(Pvi(0.0, 0.0, 10.0), Pvi(100.0, 1.0))) }
        // Overlapping curves.
        assertThrows(IllegalArgumentException::class.java) { VerticalProfile(listOf(Pvi(0.0, 0.0), Pvi(100.0, 2.0, 120.0), Pvi(200.0, 0.0, 120.0), Pvi(300.0, 1.0))) }
    }
}
