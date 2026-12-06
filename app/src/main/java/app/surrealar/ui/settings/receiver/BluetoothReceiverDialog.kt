package app.surrealar.ui.settings.receiver

import android.Manifest
import android.app.Dialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import app.surrealar.R
import app.surrealar.receiver.selection.ConnectStart
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.DiagTags
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Part V "Connect via Bluetooth": pick a PAIRED (bonded) GNSS receiver to stream NMEA over Bluetooth Classic
 * RFCOMM/SPP. Pairing itself is done in Android Settings / Emlid Flow — this dialog only lists devices that are
 * already bonded and never starts discovery (so it needs no BLUETOOTH_SCAN).
 *
 * Permissions: on Android 12+ (API 31) it requests [Manifest.permission.BLUETOOTH_CONNECT] BEFORE reading bonded
 * devices or connecting, and handles denial with a clear message (never a crash). On API ≤ 30 the legacy install-time
 * BLUETOOTH permission covers bonded-device access, so no runtime prompt is shown.
 *
 * On selection it goes through the app-scoped
 * [app.surrealar.receiver.selection.ReceiverConnectionController.connectBluetooth] (persist address/name + connection
 * type Bluetooth + selected source External, then activate EXTERNAL_BT), confirming a running capture first. It adds no
 * connection path of its own — the RFCOMM adapter validates by connecting, so there is no TCP-style pre-connect probe.
 */
class BluetoothReceiverDialog : DialogFragment() {

    private lateinit var deps: ReceiverUiDeps
    private lateinit var content: View
    private var showingAll = false
    private var deniedOnce = false

    private val statusText get() = content.findViewById<TextView>(R.id.text_bt_status)
    private val rows get() = content.findViewById<LinearLayout>(R.id.bt_rows)
    private val showAllButton get() = content.findViewById<MaterialButton>(R.id.btn_bt_show_all)
    private val actionButton get() = content.findViewById<MaterialButton>(R.id.btn_bt_action)

    private val requestConnect = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded) return@registerForActivityResult
        if (granted) populate() else { deniedOnce = true; populate() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deps = ReceiverUiDeps.from(requireContext())
        showingAll = savedInstanceState?.getBoolean(KEY_SHOW_ALL) ?: false
        deniedOnce = savedInstanceState?.getBoolean(KEY_DENIED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHOW_ALL, showingAll)
        outState.putBoolean(KEY_DENIED, deniedOnce)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext())
        content = LayoutInflater.from(builder.context).inflate(R.layout.dialog_bluetooth_receiver, null, false)
        showAllButton.setOnClickListener { showingAll = true; populate() }
        return builder
            .setTitle(R.string.bt_title)
            .setView(content)
            .setNegativeButton(R.string.bt_close, null)
            .create()
    }

    override fun onStart() {
        super.onStart()
        ensurePermissionThenPopulate()
    }

    private fun needsConnectPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    private fun hasConnectPermission(): Boolean = !needsConnectPermission() ||
        ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

    /** Requests BLUETOOTH_CONNECT first (API 31+) and only then reads bonded devices; API ≤ 30 goes straight through. */
    private fun ensurePermissionThenPopulate() {
        when {
            hasConnectPermission() -> populate()
            deniedOnce -> populate() // already asked and denied: show guidance, don't nag with another prompt
            else -> requestConnect.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }

    private fun populate() {
        rows.removeAllViews()
        showAllButton.isVisible = false
        actionButton.isVisible = false

        if (!hasConnectPermission()) {
            showStatus(getString(R.string.bt_permission_needed))
            // After a flat denial the system may suppress further prompts; send the user to app settings instead.
            if (deniedOnce && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
                showAction(R.string.bt_open_app_settings) { openAppSettings() }
            } else {
                showAction(R.string.bt_grant_permission) { requestConnect.launch(Manifest.permission.BLUETOOTH_CONNECT) }
            }
            return
        }

        val adapter = bluetoothAdapter()
        if (adapter == null) {
            showStatus(getString(R.string.bt_no_adapter))
            return
        }
        if (!adapter.isEnabled) {
            showStatus(getString(R.string.bt_disabled))
            showAction(R.string.bt_open_settings) { openBluetoothSettings() }
            return
        }

        val bonded = try {
            adapter.bondedDevices?.toList().orEmpty()
        } catch (e: SecurityException) {
            DiagnosticsLogger.w(DiagTags.RECEIVER, "Reading bonded Bluetooth devices was denied", e)
            showStatus(getString(R.string.bt_permission_needed))
            showAction(R.string.bt_open_app_settings) { openAppSettings() }
            return
        }

        if (bonded.isEmpty()) {
            showStatus(getString(R.string.bt_none_paired))
            showAction(R.string.bt_open_settings) { openBluetoothSettings() }
            return
        }

        val sorted = bonded.sortedBy { nameOf(it).lowercase() }
        val likely = sorted.filter { BluetoothReceiverMatch.isLikelyReceiver(nameOf(it)) }
        val others = sorted.filterNot { it in likely }

        val shown: List<BluetoothDevice>
        when {
            likely.isEmpty() -> {
                // Nothing obviously a receiver: show everything and say so (the user still picks theirs).
                showStatus(getString(R.string.bt_no_receiver_hint))
                shown = sorted
            }
            showingAll -> {
                showStatus(getString(R.string.bt_select_hint))
                shown = sorted
            }
            else -> {
                showStatus(getString(R.string.bt_select_hint))
                shown = likely
                if (others.isNotEmpty()) showAllButton.isVisible = true
            }
        }
        val inflater = LayoutInflater.from(rows.context)
        shown.forEach { device -> rows.addView(deviceRow(inflater, rows, device)) }
    }

    private fun deviceRow(inflater: LayoutInflater, parent: ViewGroup, device: BluetoothDevice): View {
        val name = nameOf(device)
        val address = device.address
        val v = inflater.inflate(R.layout.item_receiver_picker_row, parent, false)
        v.findViewById<ImageView>(R.id.image_picker_row).setImageResource(R.drawable.ic_bluetooth_24)
        v.findViewById<TextView>(R.id.text_picker_row_title).text = name
        v.findViewById<TextView>(R.id.text_picker_row_subtitle).apply { text = address; isVisible = true }
        val status = statusFor(address)
        v.findViewById<TextView>(R.id.text_picker_row_status).apply { text = status; isVisible = status != null }
        v.contentDescription = listOfNotNull(name, address, status).joinToString(", ")
        v.setOnClickListener { onDeviceSelected(address, name) }
        return v
    }

    /**
     * "Connected" / "Selected" when this is the saved Bluetooth receiver; null otherwise. "Connected" reflects the
     * REAL Bluetooth link state (the adapter actually CONNECTED), not merely that EXTERNAL_BT is the selected provider:
     * a selected-but-reconnecting receiver reads "Selected", never a misleading "Connected".
     */
    private fun statusFor(address: String): String? {
        val s = deps.connection.state.value
        if (!s.savedBtAddress.equals(address, ignoreCase = true)) return null
        val connected = s.activeProvider == app.surrealar.gnss.source.SourceSettings.ProviderChoice.EXTERNAL_BT &&
            s.btLink == io.github.pennstatecs.geokit.gnss.link.ReconnectingNmeaAdapter.ConnectionState.CONNECTED
        return getString(if (connected) R.string.picker_status_connected else R.string.picker_status_selected)
    }

    private fun onDeviceSelected(address: String, name: String) {
        when (deps.connection.connectBluetooth(address, name)) {
            ConnectStart.NEEDS_CAPTURE_CONFIRMATION ->
                ReceiverConfirmDialog.showBluetooth(this, address, name, dismissParent = true)
            ConnectStart.STARTED -> {
                ReceiverUi.ensureLocationService(requireContext().applicationContext)
                dismissAllowingStateLoss()
            }
            else -> dismissAllowingStateLoss()
        }
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (requireContext().getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** The device's advertised name, or its address when the name is unavailable (e.g. SecurityException). */
    private fun nameOf(device: BluetoothDevice): String =
        try { device.name?.takeIf { it.isNotBlank() } ?: device.address } catch (e: SecurityException) { device.address }

    private fun showStatus(text: String) {
        statusText.apply { this.text = text; isVisible = true }
    }

    private fun showAction(labelRes: Int, onClick: () -> Unit) {
        actionButton.apply { setText(labelRes); isVisible = true; setOnClickListener { onClick() } }
    }

    private fun openBluetoothSettings() = startSafely(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    private fun openAppSettings() = startSafely(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", requireContext().packageName, null)))

    private fun startSafely(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            DiagnosticsLogger.w(DiagTags.RECEIVER, "Could not open a system settings screen for Bluetooth", e)
        }
    }

    companion object {
        const val TAG = "BluetoothReceiverDialog"
        private const val KEY_SHOW_ALL = "show_all"
        private const val KEY_DENIED = "denied"
    }
}
