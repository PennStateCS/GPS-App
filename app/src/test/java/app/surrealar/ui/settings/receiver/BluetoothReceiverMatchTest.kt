package app.surrealar.ui.settings.receiver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The "is this paired device likely a GNSS receiver" heuristic (pure). */
class BluetoothReceiverMatchTest {

    @Test fun `Emlid Reach names match case-insensitively`() {
        listOf("Reach", "Reach6", "Reach RS2+", "reach rs4", "EMLID Reach RS4 Pro").forEach {
            assertTrue("expected a match for \"$it\"", BluetoothReceiverMatch.isLikelyReceiver(it))
        }
    }

    @Test fun `generic GNSS and other receiver families match`() {
        listOf("u-blox ZED-F9P", "ArduSimple simpleRTK2B", "Some GNSS RTK", "nmea-out", "Trimble R12").forEach {
            assertTrue("expected a match for \"$it\"", BluetoothReceiverMatch.isLikelyReceiver(it))
        }
    }

    @Test fun `unrelated devices and blank names do not match`() {
        listOf(null, "", "   ", "Galaxy Buds", "Car Audio", "JBL Speaker", "Keyboard K380").forEach {
            assertFalse("did not expect a match for \"$it\"", BluetoothReceiverMatch.isLikelyReceiver(it))
        }
    }
}
