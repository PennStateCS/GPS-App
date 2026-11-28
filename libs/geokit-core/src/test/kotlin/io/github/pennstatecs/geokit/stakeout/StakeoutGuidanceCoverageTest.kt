package io.github.pennstatecs.geokit.stakeout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Edge cases for stakeout guidance that the behaviour tests leave open: the state snapshot defaults,
 * every compass word (sector boundaries are the 22.5 deg half-sectors of an 8-point rose), missing
 * speed, and the default feedback interval.
 */
class StakeoutGuidanceCoverageTest {

    @Test
    fun `default state is an inactive north-up snapshot with nothing known`() {
        val s = StakeoutGuidanceState()
        assertFalse(s.isActive)
        assertNull(s.targetName)
        assertNull(s.distanceMeters)
        assertNull(s.bearingToTargetDeg)
        assertNull(s.relativeBearingDeg)
        assertNull(s.headingDeg)
        assertEquals(HeadingSource.NORTH_UP, s.headingSource)
        assertNull(s.horizontalAccuracyMeters)
        assertNull(s.deltaNorthMeters)
        assertNull(s.deltaEastMeters)
        assertFalse(s.lowAccuracy)
        assertEquals(StakeoutStatus.NO_TARGET, s.status)
    }

    @Test
    fun `state copy keeps values and equality is by value`() {
        val a = StakeoutGuidanceState(
            isActive = true,
            targetName = "CP1",
            distanceMeters = 3.0,
            bearingToTargetDeg = 45.0,
            relativeBearingDeg = 15.0,
            headingDeg = 30.0,
            headingSource = HeadingSource.COMPASS,
            horizontalAccuracyMeters = 0.02,
            deltaNorthMeters = 2.1213,
            deltaEastMeters = 2.1213,
            lowAccuracy = false,
            status = StakeoutStatus.NAVIGATING,
        )
        val b = a.copy()
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, a.copy(status = StakeoutStatus.AT_TARGET))
        assertEquals("CP1", b.targetName)
    }

    @Test
    fun `every eight-point direction word at sector centres`() {
        val expected = listOf(
            0.0 to "north", 45.0 to "northeast", 90.0 to "east", 135.0 to "southeast",
            180.0 to "south", 225.0 to "southwest", 270.0 to "west", 315.0 to "northwest",
        )
        for ((deg, word) in expected) assertEquals("bearing $deg", word, StakeoutGuidance.directionWord(deg))
    }

    @Test
    fun `direction word sector edges follow half-sector rounding`() {
        // 22.5 deg is the first NE degree, 22.4999 still north; 337.5 wraps back to north.
        assertEquals("north", StakeoutGuidance.directionWord(22.4999))
        assertEquals("northeast", StakeoutGuidance.directionWord(22.5))
        assertEquals("northwest", StakeoutGuidance.directionWord(337.4999))
        assertEquals("north", StakeoutGuidance.directionWord(337.5))
        // Negative and >360 bearings are the same direction.
        assertEquals("west", StakeoutGuidance.directionWord(-90.0))
        assertEquals("east", StakeoutGuidance.directionWord(450.0))
    }

    @Test
    fun `non-finite bearing falls back to north`() {
        assertEquals("north", StakeoutGuidance.directionWord(Double.NaN))
        assertEquals("north", StakeoutGuidance.directionWord(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `unknown speed is treated as stationary so course is ignored`() {
        val (src, heading) = StakeoutGuidance.resolveHeading(
            preferCompass = false, compassHeadingDeg = null, courseOverGroundDeg = 90.0, speedMps = null,
        )
        assertEquals(HeadingSource.NORTH_UP, src)
        assertNull(heading)
    }

    @Test
    fun `unknown speed with zero moving threshold uses the course`() {
        val (src, heading) = StakeoutGuidance.resolveHeading(
            preferCompass = false, compassHeadingDeg = null, courseOverGroundDeg = -90.0, speedMps = null,
            minMovingSpeedMps = 0.0,
        )
        assertEquals(HeadingSource.COURSE_OVER_GROUND, src)
        assertEquals(270.0, heading!!, 0.0)
    }

    @Test
    fun `moving without a course over ground falls back to north-up`() {
        val (src, heading) = StakeoutGuidance.resolveHeading(
            preferCompass = true, compassHeadingDeg = null, courseOverGroundDeg = null, speedMps = 5.0,
        )
        assertEquals(HeadingSource.NORTH_UP, src)
        assertNull(heading)
    }

    @Test
    fun `compass heading is normalised to 0-360`() {
        val (src, heading) = StakeoutGuidance.resolveHeading(
            preferCompass = true, compassHeadingDeg = -10.0, courseOverGroundDeg = null, speedMps = null,
        )
        assertEquals(HeadingSource.COMPASS, src)
        assertEquals(350.0, heading!!, 1e-12)
    }

    @Test
    fun `normalize180 keeps plus 180 and maps minus 180 to plus 180`() {
        assertEquals(180.0, StakeoutGuidance.normalize180(180.0), 0.0)
        assertEquals(180.0, StakeoutGuidance.normalize180(-180.0), 0.0)
        assertEquals(-179.0, StakeoutGuidance.normalize180(181.0), 1e-12)
    }

    @Test
    fun `stale check is strictly greater than the window`() {
        assertFalse(StakeoutGuidance.isPositionStale(1000L, 3000L, 2000L))
        assertEquals(true, StakeoutGuidance.isPositionStale(1000L, 3001L, 2000L))
    }

    @Test
    fun `low accuracy exactly at the warning threshold is not low`() {
        assertFalse(StakeoutGuidance.isLowAccuracy(0.05, 0.05))
    }

    @Test
    fun `default feedback gate throttles navigating pulses to four seconds`() {
        val gate = StakeoutFeedbackGate()
        assertEquals(StakeoutFeedback.NAVIGATING_PULSE, gate.onUpdate(StakeoutStatus.NAVIGATING, 0L))
        assertEquals(StakeoutFeedback.NONE, gate.onUpdate(StakeoutStatus.NAVIGATING, 3999L))
        assertEquals(StakeoutFeedback.NAVIGATING_PULSE, gate.onUpdate(StakeoutStatus.NAVIGATING, 4000L))
    }

    @Test
    fun `moving from within tolerance to at target does not refire arrival`() {
        val gate = StakeoutFeedbackGate()
        assertEquals(StakeoutFeedback.ENTERED_TOLERANCE, gate.onUpdate(StakeoutStatus.WITHIN_TOLERANCE, 0L))
        assertEquals(StakeoutFeedback.NONE, gate.onUpdate(StakeoutStatus.AT_TARGET, 10L))
        // Losing position clears the latch, so arrival fires again afterwards.
        assertEquals(StakeoutFeedback.NONE, gate.onUpdate(StakeoutStatus.WAITING_FOR_POSITION, 20L))
        assertEquals(StakeoutFeedback.ENTERED_TOLERANCE, gate.onUpdate(StakeoutStatus.AT_TARGET, 30L))
    }
}
