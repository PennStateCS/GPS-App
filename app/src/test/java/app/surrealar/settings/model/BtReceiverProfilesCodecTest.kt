package app.surrealar.settings.model

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** `external_bt_profiles` JSON (Robolectric: Android's org.json). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class BtReceiverProfilesCodecTest {

    @Test fun `round trip keeps entries`() {
        val map = mapOf("aa:bb:cc:dd:ee:ff" to "reach_rs2_plus", "11:22:33:44:55:66" to "reach_rs4")
        assertEquals(map, BtReceiverProfilesCodec.decode(BtReceiverProfilesCodec.encode(map)))
    }

    @Test fun `addresses are case-insensitive (stored and read lower-cased)`() {
        val map = BtReceiverProfilesCodec.with(emptyMap(), "AA:BB:CC:DD:EE:FF", "reach_rs4_pro")
        assertEquals("reach_rs4_pro", map["aa:bb:cc:dd:ee:ff"])
        assertEquals("reach_rs4_pro", BtReceiverProfilesCodec.profileKeyFor(map, "aa:BB:cc:DD:ee:FF"))
        // And it survives a round trip with a differently-cased key.
        val decoded = BtReceiverProfilesCodec.decode("""{"AA:BB:CC:DD:EE:FF":"reach_rs4"}""")
        assertEquals("reach_rs4", decoded["aa:bb:cc:dd:ee:ff"])
    }

    @Test fun `with replaces the model for an address`() {
        var map = BtReceiverProfilesCodec.with(emptyMap(), "aa:bb:cc:dd:ee:ff", "reach_rs2_plus")
        map = BtReceiverProfilesCodec.with(map, "AA:BB:CC:DD:EE:FF", "reach_rs4")
        assertEquals(1, map.size)
        assertEquals("reach_rs4", map["aa:bb:cc:dd:ee:ff"])
    }

    @Test fun `profileKeyFor returns null for an unknown or null address`() {
        val map = mapOf("aa:bb:cc:dd:ee:ff" to "reach_rs4")
        assertNull(BtReceiverProfilesCodec.profileKeyFor(map, "00:00:00:00:00:00"))
        assertNull(BtReceiverProfilesCodec.profileKeyFor(map, null))
    }

    @Test fun `an unknown stored profile key resolves to the default profile on read`() {
        val map = BtReceiverProfilesCodec.decode("""{"aa:bb:cc:dd:ee:ff":"no_such_profile"}""")
        // The raw key is kept (harmless), but resolving it yields the default — never an exception.
        assertEquals("no_such_profile", map["aa:bb:cc:dd:ee:ff"])
        assertEquals(ExternalReceiverProfile.DEFAULT,
            ExternalReceiverProfile.fromPrefKey(map["aa:bb:cc:dd:ee:ff"]))
    }

    @Test fun `corrupt or blank JSON reads as empty, never throws`() {
        for (bad in listOf("", "   ", "{", "not json", "[1,2]", "null")) {
            assertEquals(bad, emptyMap<String, String>(), BtReceiverProfilesCodec.decode(bad))
        }
        assertEquals(emptyMap<String, String>(), BtReceiverProfilesCodec.decode(null))
    }

    @Test fun `blank addresses and values are dropped`() {
        val decoded = BtReceiverProfilesCodec.decode("""{"aa:bb:cc:dd:ee:ff":"","  ":"reach_rs4","11:22:33:44:55:66":"reach_rs2_plus"}""")
        assertEquals(mapOf("11:22:33:44:55:66" to "reach_rs2_plus"), decoded)
    }
}
