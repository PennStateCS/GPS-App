package app.surrealar.settings.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalReceiverProfileTest {

    @Test
    fun defaultIsRs2Plus_preservingExistingBehavior() {
        assertEquals(ExternalReceiverProfile.REACH_RS2_PLUS, ExternalReceiverProfile.DEFAULT)
        assertEquals("RS2+", ExternalReceiverProfile.DEFAULT.shortLabel)
    }

    @Test
    fun fromPrefKey_roundTripsEveryProfile() {
        ExternalReceiverProfile.entries.forEach { p ->
            assertEquals(p, ExternalReceiverProfile.fromPrefKey(p.prefKey))
        }
    }

    @Test
    fun fromPrefKey_unknownOrNull_fallsBackToDefault() {
        assertEquals(ExternalReceiverProfile.DEFAULT, ExternalReceiverProfile.fromPrefKey(null))
        assertEquals(ExternalReceiverProfile.DEFAULT, ExternalReceiverProfile.fromPrefKey(""))
        assertEquals(ExternalReceiverProfile.DEFAULT, ExternalReceiverProfile.fromPrefKey("nope"))
    }

    @Test
    fun allProfilesDefaultTo9000_theEmlidNmeaPositionStreamingPort() {
        // 9000 is Emlid's NMEA position-streaming output; 9001 is the base/corrections (RTCM) port.
        ExternalReceiverProfile.entries.forEach { assertEquals(9000, it.defaultPort) }
        assert(ExternalReceiverProfile.REACH_RS4.hint!!.contains("Position Streaming", ignoreCase = true))
        assert(ExternalReceiverProfile.REACH_RS4_PRO.hint!!.contains("NMEA", ignoreCase = true))
        assertNull(ExternalReceiverProfile.REACH_RS2_PLUS.hint)
        assertNull(ExternalReceiverProfile.GENERIC_NMEA_TCP.hint)
    }

    @Test
    fun portForProfileChange_preservesAUserTypedPortAcrossProfileSwitch() {
        // Regression: a port the user typed must survive a profile switch, even one (9001) that
        // used to be a profile default. Previously 9000/9001 were clobbered to the new default.
        assertEquals(9001, ExternalReceiverProfile.portForProfileChange(
            9001, ExternalReceiverProfile.REACH_RS2_PLUS, ExternalReceiverProfile.REACH_RS4))
        assertEquals(2947, ExternalReceiverProfile.portForProfileChange(
            2947, ExternalReceiverProfile.GENERIC_NMEA_TCP, ExternalReceiverProfile.REACH_RS4_PRO))
    }

    @Test
    fun portForProfileChange_appliesNewDefaultWhenStillFollowingThePreviousDefault() {
        // currentPort equals the previous profile's default → not customized → take the new default.
        assertEquals(9000, ExternalReceiverProfile.portForProfileChange(
            9000, ExternalReceiverProfile.REACH_RS2_PLUS, ExternalReceiverProfile.REACH_RS4))
    }

    @Test
    fun portForProfileChange_appliesNewDefaultForNullOrInvalid() {
        assertEquals(9000, ExternalReceiverProfile.portForProfileChange(
            null, ExternalReceiverProfile.GENERIC_NMEA_TCP, ExternalReceiverProfile.REACH_RS4))
        assertEquals(9000, ExternalReceiverProfile.portForProfileChange(
            0, ExternalReceiverProfile.REACH_RS2_PLUS, ExternalReceiverProfile.REACH_RS4))
        assertEquals(9000, ExternalReceiverProfile.portForProfileChange(
            70000, ExternalReceiverProfile.REACH_RS4, ExternalReceiverProfile.GENERIC_NMEA_TCP))
    }

    @Test
    fun labels_areDistinctAndHumanReadable() {
        assertEquals("Emlid Reach RS4", ExternalReceiverProfile.REACH_RS4.label)
        assertEquals("Emlid Reach RS4 Pro", ExternalReceiverProfile.REACH_RS4_PRO.label)
        assertEquals("RS4", ExternalReceiverProfile.REACH_RS4.shortLabel)
        assertEquals("RS4 Pro", ExternalReceiverProfile.REACH_RS4_PRO.shortLabel)
    }
}
