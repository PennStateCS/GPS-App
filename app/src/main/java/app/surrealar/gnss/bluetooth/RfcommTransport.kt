package app.surrealar.gnss.bluetooth

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.io.InputStream
import java.util.UUID

/**
 * Narrow seam over one Android Bluetooth RFCOMM/SPP connection, so [BluetoothRfcommNmeaSource]'s
 * connect / read / cancel lifecycle can be exercised on a plain JVM (no radio, no `BluetoothSocket`).
 *
 * A connection is created **not yet connected**; the source publishes it so [close] can abort an
 * in-flight [connect] (or a blocked [inputStream] `read`) before calling [connect]. [close] is
 * idempotent and MUST unblock a concurrent [connect]/`read` — exactly like `BluetoothSocket.close()`.
 */
public interface RfcommConnection {
    /** Blocking connect; throws on failure. A concurrent [close] aborts it. */
    public fun connect()

    /** The connected socket's input stream — only valid after a successful [connect]. */
    public fun inputStream(): InputStream

    /** Idempotent close; aborts an in-flight [connect] and any blocked `read` on [inputStream]. */
    public fun close()
}

/**
 * Resolves the configured receiver and opens fresh RFCOMM connections to it. The single Android
 * dependency of [BluetoothRfcommNmeaSource]; tests inject a fake so the lifecycle is deterministic.
 */
public interface RfcommTransport {
    /**
     * Checks the connect preconditions for the saved device (a configured address, the runtime
     * permission, the adapter enabled, a resolvable device). On success returns a [Prepared.Ready]
     * whose `open` makes a fresh, not-yet-connected [RfcommConnection] per connect attempt; otherwise
     * a [Prepared.Unavailable] naming why, which the source maps to its existing diagnostic line.
     */
    public suspend fun prepare(): Prepared
}

/** Outcome of [RfcommTransport.prepare]. */
public sealed interface Prepared {
    /** Ready to connect. [deviceTag] is a stable, non-identifying label; [open] makes fresh connections. */
    public class Ready(public val deviceTag: String, public val open: () -> RfcommConnection) : Prepared

    /** Cannot connect; [reason] selects the source's throttle key + diagnostic message. */
    public class Unavailable(public val reason: Reason) : Prepared

    /** Why a connection cannot be attempted (mirrors the source's pre-connect skip reasons). */
    public enum class Reason { NO_DEVICE, NO_PERMISSION, BT_OFF, BAD_DEVICE }
}

/**
 * Production [RfcommTransport] backed by Android `BluetoothSocket` (secure RFCOMM on the standard SPP
 * UUID). All of the source's Android Bluetooth coupling lives here, isolated from the streaming
 * lifecycle. The runtime permission is checked before any `BluetoothSocket`/`BluetoothDevice` call.
 *
 * @param deviceAddress the saved paired receiver's address, read once per [prepare] (null/blank = none).
 */
public class AndroidRfcommTransport(
    context: Context,
    private val deviceAddress: suspend () -> String?,
    private val sppUuid: UUID,
) : RfcommTransport {

    private val appContext: Context = context.applicationContext
    private val btManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    override suspend fun prepare(): Prepared {
        val address = deviceAddress()
        if (address.isNullOrBlank()) return Prepared.Unavailable(Prepared.Reason.NO_DEVICE)
        if (!hasConnectPermission()) return Prepared.Unavailable(Prepared.Reason.NO_PERMISSION)
        val adapter = btManager?.adapter
        if (adapter == null || !adapter.isEnabled) return Prepared.Unavailable(Prepared.Reason.BT_OFF)
        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return Prepared.Unavailable(Prepared.Reason.BAD_DEVICE)
        val tag = "bt…" + (runCatching { device.address }.getOrNull()?.takeLast(5) ?: "bt?")
        // Permission is confirmed above; the socket factory call below is guarded by it.
        return Prepared.Ready(tag) {
            AndroidRfcommConnection(device.createRfcommSocketToServiceRecord(sppUuid))
        }
    }

    private fun hasConnectPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT
        else Manifest.permission.BLUETOOTH
        return ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
    }

    /** Thin [RfcommConnection] wrapper over a single `BluetoothSocket`. */
    private class AndroidRfcommConnection(private val socket: BluetoothSocket) : RfcommConnection {
        override fun connect() { socket.connect() }
        override fun inputStream(): InputStream = socket.inputStream
        override fun close() { runCatching { socket.close() } }
    }
}
