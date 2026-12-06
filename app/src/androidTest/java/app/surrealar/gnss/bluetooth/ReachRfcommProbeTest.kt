package app.surrealar.gnss.bluetooth

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * HARDWARE DIAGNOSTIC (not a CI test): opens a Bluetooth Classic RFCOMM/SPP socket to a
 * paired Emlid Reach receiver, reads live NMEA for a bounded window, validates framing and
 * checksums, and logs a sanitized summary (NO coordinates) under tag [TAG].
 *
 * It is a probe, not the production transport. It characterises how the receiver's SPP must be
 * reached: it retries a SECURE RFCOMM connect, and ONLY if every secure attempt fails does it
 * try an INSECURE socket — purely to learn which the receiver requires. Shipping an insecure
 * socket needs an explicit security review (see assignment constraint); this probe never makes
 * that choice for production, it only reports it.
 *
 * SKIPS (never fails) when there is no adapter / permission / matching bonded device, so it is
 * inert on CI and on machines without the hardware paired.
 *
 * Run (app APK already installed; targets this class only):
 *   adb shell pm grant app.surrealar android.permission.BLUETOOTH_CONNECT
 *   adb shell am instrument -w -e class app.surrealar.gnss.bluetooth.ReachRfcommProbeTest \
 *     app.surrealar.test/androidx.test.runner.AndroidJUnitRunner
 * Args: -e reachName Reach6 | -e reachUuid <uuid> | -e readSeconds 15 | -e allowInsecure false
 *   | -e rawOut <filename>  — also write the captured sentences to the app external files dir
 *     (getExternalFilesDir), for pulling + sanitizing into a replay fixture. The file holds REAL
 *     coordinates: pull it to a scratch location and run the non-reversible sanitizer before any
 *     commit; NEVER commit the raw file or the sanitizer's --ref/--seed.
 */
@RunWith(AndroidJUnit4::class)
class ReachRfcommProbeTest {

    private companion object {
        const val TAG = "ReachRfcommProbe"
        // VERIFIED on RS2 (fw 33.1): the Bluetooth NMEA position stream is served on the STANDARD
        // SPP UUID below, and a SECURE RFCOMM connect succeeds on the first attempt. The custom
        // Emlid UUID ab0ba111-b9d7-4d3a-a624-21fb75fc0000 (seen in cached SDP) is Emlid's own
        // app/control SPP (used by Emlid Flow), NOT the NMEA stream — connecting to it is refused.
        const val DEFAULT_UUID = "00001101-0000-1000-8000-00805f9b34fb"
        const val DEFAULT_NAME = "Reach6"
        const val DEFAULT_READ_SECONDS = 15L
        const val SECURE_ATTEMPTS = 3
        const val INSECURE_ATTEMPTS = 2
        const val CONNECT_TIMEOUT_MS = 8_000L
        const val BACKOFF_MS = 700L
    }

    private fun arg(key: String): String? =
        InstrumentationRegistry.getArguments().getString(key)

    private fun checksumOk(line: String): Boolean {
        if (!line.startsWith("$") || !line.contains("*")) return false
        val body = line.substring(1, line.indexOf('*'))
        val given = line.substringAfter('*').trim().take(2)
        if (given.length < 2) return false
        var x = 0
        for (b in body.toByteArray(Charsets.US_ASCII)) x = x xor b.toInt()
        return "%02X".format(x) == given.uppercase()
    }

    /** One connect attempt with a watchdog that closes the socket if connect() hangs. */
    private fun connectOnce(makeSocket: () -> BluetoothSocket): Pair<BluetoothSocket?, String?> {
        val socket = makeSocket()
        var connected = false
        val watchdog = thread(start = true) {
            val deadline = System.currentTimeMillis() + CONNECT_TIMEOUT_MS
            while (System.currentTimeMillis() < deadline && !connected) Thread.sleep(50)
            if (!connected) runCatching { socket.close() }
        }
        val err = runCatching { socket.connect(); connected = true }.exceptionOrNull()
        watchdog.join(300)
        return if (connected) socket to null else { runCatching { socket.close() }; null to (err?.message ?: "unknown") }
    }

    @Test
    fun readsNmeaFromReachOverSpp() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        assumeNotNull("no Bluetooth adapter on this device", adapter)
        assumeTrue("Bluetooth is disabled", adapter!!.isEnabled)

        val wantName = arg("reachName") ?: DEFAULT_NAME
        val uuid = UUID.fromString(arg("reachUuid") ?: DEFAULT_UUID)
        val readMs = (arg("readSeconds")?.toLongOrNull() ?: DEFAULT_READ_SECONDS) * 1000L
        val allowInsecure = arg("allowInsecure")?.toBoolean() ?: true

        val bonded: Set<BluetoothDevice> = try {
            adapter.bondedDevices ?: emptySet()
        } catch (e: SecurityException) {
            assumeTrue("BLUETOOTH_CONNECT not granted: ${e.message}", false); emptySet()
        }
        Log.i(TAG, "bonded device count=${bonded.size}")
        // Prefer an exact name match (so "Reach" targets the RS4 Pro, not "Reach6"), then substring.
        val device = bonded.firstOrNull { runCatching { it.name }.getOrNull()?.equals(wantName, true) == true }
            ?: bonded.firstOrNull { runCatching { it.name }.getOrNull()?.contains(wantName, true) == true }
        assumeNotNull("no bonded device whose name contains '$wantName' (pair the receiver first)", device)
        Log.i(TAG, "target='${runCatching { device!!.name }.getOrNull()}' uuid=$uuid readWindowMs=$readMs allowInsecure=$allowInsecure")

        // Characterise the connect: secure first (retried), insecure only as a last resort.
        var socket: BluetoothSocket? = null
        var method = ""
        val errors = ArrayList<String>()
        for (i in 1..SECURE_ATTEMPTS) {
            val (s, e) = connectOnce { device!!.createRfcommSocketToServiceRecord(uuid) }
            if (s != null) { socket = s; method = "SECURE (attempt $i)"; break }
            errors += "secure#$i: $e"; Log.w(TAG, "secure connect attempt $i failed: $e"); Thread.sleep(BACKOFF_MS)
        }
        if (socket == null && allowInsecure) {
            for (i in 1..INSECURE_ATTEMPTS) {
                val (s, e) = connectOnce { device!!.createInsecureRfcommSocketToServiceRecord(uuid) }
                if (s != null) { socket = s; method = "INSECURE (attempt $i) — NEEDS SECURITY REVIEW before production"; break }
                errors += "insecure#$i: $e"; Log.w(TAG, "insecure connect attempt $i failed: $e"); Thread.sleep(BACKOFF_MS)
            }
        }
        assertTrue(
            "RFCOMM connect to '$wantName' at $uuid failed on all attempts " +
                "(SPP server not serving this UUID? Position streaming 1 != Bluetooth? another client holding it?): $errors",
            socket != null,
        )
        Log.i(TAG, "RFCOMM connected via $method")

        val lines = ArrayList<String>()
        var totalBytes = 0L
        val reader = thread(start = true) {
            val buf = ByteArray(4096)
            val acc = StringBuilder()
            val input: InputStream = socket!!.inputStream
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    totalBytes += n
                    acc.append(String(buf, 0, n, Charsets.US_ASCII))
                    var nl = acc.indexOf("\n")
                    while (nl >= 0) {
                        val line = acc.substring(0, nl).trim()
                        if (line.isNotEmpty()) synchronized(lines) { lines.add(line) }
                        acc.delete(0, nl + 1)
                        nl = acc.indexOf("\n")
                    }
                }
            } catch (_: Exception) { /* socket closed at deadline — expected */ }
        }
        Thread.sleep(readMs)
        runCatching { socket!!.close() }
        reader.join(1000)

        val snapshot = synchronized(lines) { lines.toList() }
        arg("rawOut")?.let { name ->
            val f = java.io.File(ctx.getExternalFilesDir(null), name)
            runCatching { f.writeText(snapshot.joinToString("\n", postfix = "\n")) }
                .onSuccess { Log.i(TAG, "rawOut wrote ${snapshot.size} lines to ${f.absolutePath}") }
                .onFailure { Log.w(TAG, "rawOut write failed: ${it.message}") }
        }
        val dollar = snapshot.filter { it.startsWith("$") }
        val bad = dollar.count { !checksumOk(it) }
        val types = dollar.groupingBy {
            val tag = it.substringBefore('*').removePrefix("$").substringBefore(',')
            if (tag.length >= 5) tag.substring(2) else tag
        }.eachCount()
        val gga = dollar.filter { val t = it.substringBefore(','); t.length >= 5 && t.substring(3) == "GGA" }
        val ggaQuality = gga.mapNotNull { it.split(",").getOrNull(6)?.ifBlank { null } }.groupingBy { it }.eachCount()
        val rateHz = if (readMs > 0) "%.1f".format(dollar.size * 1000.0 / readMs) else "?"

        Log.i(TAG, "===== Reach SPP NMEA summary (no coordinates) =====")
        Log.i(TAG, "connectMethod=$method")
        Log.i(TAG, "bytes=$totalBytes  lines=${snapshot.size}  \$-sentences=${dollar.size}  ~$rateHz/s  badChecksum=$bad")
        Log.i(TAG, "types=${types.toSortedMap()}")
        Log.i(TAG, "ggaFixQuality(field6)=$ggaQuality")

        assertTrue(
            "connected but received no NMEA in ${readMs}ms — check Position streaming 1 = Bluetooth/NMEA on the receiver",
            dollar.isNotEmpty(),
        )
        assertEquals("one or more NMEA sentences failed checksum", 0, bad)
    }
}
