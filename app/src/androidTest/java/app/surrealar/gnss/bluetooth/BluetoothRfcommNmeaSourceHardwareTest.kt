package app.surrealar.gnss.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.surrealar.gnss.external.DiagnosticsLinkLog
import app.surrealar.gnss.external.LiveNmeaRegistry
import io.github.pennstatecs.geokit.gnss.model.Fix
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/**
 * HARDWARE DIAGNOSTIC (not a CI test): drives the PRODUCTION [BluetoothRfcommNmeaSource] against a
 * paired Emlid Reach receiver, exactly as the app wires it (LiveNmeaRegistry + DiagnosticsLinkLog),
 * and asserts it connects over RFCOMM/SPP and publishes valid fixes. This is the production-code
 * counterpart of ReachRfcommProbeTest (which is a standalone probe): it exercises the connect-retry,
 * the ByteLineFramer, the NmeaFuser pipeline and fix publication — the real streaming path.
 *
 * SKIPS (never fails) when there is no adapter / permission / matching bonded device, so it is inert
 * on CI and on machines without the hardware paired. Logs a sanitized summary (NO coordinates).
 *
 * Run (app APK already installed):
 *   adb shell pm grant app.surrealar android.permission.BLUETOOTH_CONNECT
 *   adb shell am instrument -w -e class app.surrealar.gnss.bluetooth.BluetoothRfcommNmeaSourceHardwareTest \
 *     app.surrealar.test/androidx.test.runner.AndroidJUnitRunner
 * Args: -e reachName Reach6  (RS2) | Reach (RS4 Pro);  -e waitSeconds 25
 */
@RunWith(AndroidJUnit4::class)
class BluetoothRfcommNmeaSourceHardwareTest {

    private companion object {
        const val TAG = "BtRfcommSourceHwTest"
        const val DEFAULT_NAME = "Reach6"
        const val DEFAULT_WAIT_SECONDS = 25L
        const val TARGET_FIXES = 3
    }

    private fun arg(key: String): String? =
        InstrumentationRegistry.getArguments().getString(key)

    @Test
    fun productionSourcePublishesFixesOverBluetooth() {
        val ctx: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        assumeNotNull("no Bluetooth adapter on this device", adapter)
        assumeTrue("Bluetooth is disabled", adapter!!.isEnabled)

        val wantName = arg("reachName") ?: DEFAULT_NAME
        val waitMs = (arg("waitSeconds")?.toLongOrNull() ?: DEFAULT_WAIT_SECONDS) * 1000L

        val bonded: Set<BluetoothDevice> = try {
            adapter.bondedDevices ?: emptySet()
        } catch (e: SecurityException) {
            assumeTrue("BLUETOOTH_CONNECT not granted: ${e.message}", false); emptySet()
        }
        // Prefer an exact name match (so "Reach" targets the RS4 Pro, not "Reach6"), then substring.
        val device = bonded.firstOrNull { runCatching { it.name }.getOrNull()?.equals(wantName, true) == true }
            ?: bonded.firstOrNull { runCatching { it.name }.getOrNull()?.contains(wantName, true) == true }
        assumeNotNull("no bonded device whose name contains '$wantName' (pair the receiver first)", device)
        val address = runCatching { device!!.address }.getOrNull()
        assumeNotNull("bonded device has no address", address)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val source = BluetoothRfcommNmeaSource(
            context = ctx,
            scope = scope,
            deviceAddress = { address },
            registry = LiveNmeaRegistry.create(),
            linkLog = DiagnosticsLinkLog,
        )

        val fixes = CopyOnWriteArrayList<Fix>()
        val rawSeen = java.util.concurrent.atomic.AtomicInteger(0)
        val collectFixes = scope.launch { source.parsedFixes().collect { fixes.add(it) } }
        val collectRaw = scope.launch { source.rawNmeaEvents().collect { rawSeen.incrementAndGet() } }

        try {
            source.start()
            val got = runBlocking {
                withTimeoutOrNull(waitMs) {
                    while (fixes.size < TARGET_FIXES) delay(200)
                    true
                } ?: false
            }
            val active = source.isConnectionActive()
            val snapshot = fixes.toList()
            val valid = snapshot.filter {
                val la = it.latDeg; val lo = it.lonDeg
                la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0
            }
            Log.i(TAG, "===== production BluetoothRfcommNmeaSource summary (no coordinates) =====")
            Log.i(TAG, "connectionActive=$active fixes=${snapshot.size} validFixes=${valid.size} rawEvents=${rawSeen.get()}")
            snapshot.firstOrNull()?.let { Log.i(TAG, "firstFix provider=${it.provider} rtk=${it.rtkStatus} sats=${it.satsUsed ?: "?"}") }

            assertTrue("production source did not connect over Bluetooth within ${waitMs}ms (got=$got active=$active)", snapshot.isNotEmpty())
            assertTrue("no raw NMEA activity observed", rawSeen.get() > 0)
            assertTrue("no fix with valid lat/lon published", valid.isNotEmpty())
        } finally {
            source.stop()
            collectFixes.cancel()
            collectRaw.cancel()
            scope.cancel()
        }
    }
}
