package app.surrealar.ui.settings.receiver

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import app.surrealar.R
import app.surrealar.receiver.selection.ReceiverSelectionState
import app.surrealar.settings.model.ExternalReceiverProfile
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.DiagTags
import com.google.android.material.button.MaterialButton
import java.util.Locale

/**
 * Renders the Bluetooth paired-receiver section of the unified receiver picker ([ReceiverPickerSheet]). It only lists
 * PAIRED (bonded) devices and never starts discovery (so it needs no `BLUETOOTH_SCAN`); the host Fragment owns the
 * `BLUETOOTH_CONNECT` runtime request and hands this a resolved permission result.
 *
 * Host-agnostic: it fills a container inflated from `item_receiver_bluetooth_section` and reports device taps and the
 * permission/settings actions through [Callbacks]. Connecting is left to the host, which goes through the app-scoped
 * [app.surrealar.receiver.selection.ReceiverConnectionController.connectBluetooth]; this adds no connection path of its
 * own. The saved Bluetooth receiver's row shows its REAL link state via [ReceiverPickerRows.btStatus].
 */
object BluetoothPickerSection {

    interface Callbacks {
        fun onDevice(address: String, name: String)
        fun onShowAll()
        fun onShowReceiversOnly()
        fun onRequestPermission()
        fun onOpenAppSettings()
        fun onOpenBluetoothSettings()
    }

    /** True on API 31+ where reading bonded devices / connecting needs the runtime BLUETOOTH_CONNECT permission. */
    fun needsConnectPermission(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    fun hasConnectPermission(context: Context): Boolean = !needsConnectPermission() ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /**
     * Fills [section] (an inflated `item_receiver_bluetooth_section`) with the current Bluetooth state: a guidance /
     * status line, the paired-receiver rows, and an optional action button (grant permission / open settings) or a
     * "show all paired" button. [state] drives the saved receiver's row status; [statusLabel] maps it to text.
     */
    fun render(
        context: Context,
        section: ViewGroup,
        state: ReceiverSelectionState,
        showingAll: Boolean,
        deniedOnce: Boolean,
        canRequestAgain: Boolean,
        statusLabel: (PickerRowStatus) -> String,
        callbacks: Callbacks,
    ) {
        val statusView = section.findViewById<TextView>(R.id.text_bt_status)
        val rows = section.findViewById<LinearLayout>(R.id.bt_rows)
        val showAll = section.findViewById<MaterialButton>(R.id.btn_bt_show_all)
        val action = section.findViewById<MaterialButton>(R.id.btn_bt_action)

        rows.removeAllViews()
        statusView.isVisible = false
        showAll.isVisible = false
        action.isVisible = false

        fun showStatus(text: String) { statusView.apply { this.text = text; isVisible = true } }
        fun showAction(labelRes: Int, onClick: () -> Unit) {
            action.apply { setText(labelRes); isVisible = true; setOnClickListener { onClick() } }
        }

        if (!hasConnectPermission(context)) {
            showStatus(context.getString(R.string.bt_permission_needed))
            // After a flat denial the system may suppress further prompts; send the user to app settings instead.
            if (deniedOnce && !canRequestAgain) showAction(R.string.bt_open_app_settings) { callbacks.onOpenAppSettings() }
            else showAction(R.string.bt_grant_permission) { callbacks.onRequestPermission() }
            return
        }

        val adapter = bluetoothAdapter(context)
        if (adapter == null) {
            showStatus(context.getString(R.string.bt_no_adapter))
            return
        }
        if (!adapter.isEnabled) {
            showStatus(context.getString(R.string.bt_disabled))
            showAction(R.string.bt_open_settings) { callbacks.onOpenBluetoothSettings() }
            return
        }

        val bonded = try {
            adapter.bondedDevices?.toList().orEmpty()
        } catch (e: SecurityException) {
            DiagnosticsLogger.w(DiagTags.RECEIVER, "Reading bonded Bluetooth devices was denied", e)
            showStatus(context.getString(R.string.bt_permission_needed))
            showAction(R.string.bt_open_app_settings) { callbacks.onOpenAppSettings() }
            return
        }

        if (bonded.isEmpty()) {
            showStatus(context.getString(R.string.bt_none_paired))
            showAction(R.string.bt_open_settings) { callbacks.onOpenBluetoothSettings() }
            return
        }

        val sorted = bonded.sortedBy { nameOf(it).lowercase() }
        val likely = sorted.filter { BluetoothReceiverMatch.isLikelyReceiver(nameOf(it)) }
        val others = sorted.filterNot { it in likely }

        val shown: List<BluetoothDevice>
        when {
            likely.isEmpty() -> {
                // Nothing obviously a receiver: show everything and say so (the user still picks theirs).
                showStatus(context.getString(R.string.bt_no_receiver_hint))
                shown = sorted
            }
            showingAll -> {
                showStatus(context.getString(R.string.bt_select_hint))
                shown = sorted
                // The list was filtered to likely receivers before "show all": let the user return to it.
                if (others.isNotEmpty()) {
                    showAll.apply {
                        setText(R.string.bt_show_receivers_only); isVisible = true
                        setOnClickListener { callbacks.onShowReceiversOnly() }
                    }
                }
            }
            else -> {
                showStatus(context.getString(R.string.bt_select_hint))
                shown = likely
                if (others.isNotEmpty()) {
                    showAll.apply {
                        setText(R.string.bt_show_all_paired); isVisible = true
                        setOnClickListener { callbacks.onShowAll() }
                    }
                }
            }
        }
        // Pairing a new receiver is always reachable from the list, not only when nothing is paired yet.
        showAction(R.string.bt_pair_another) { callbacks.onOpenBluetoothSettings() }

        val duplicateNames = shown.groupingBy { nameOf(it) }.eachCount().filterValues { it > 1 }.keys
        val inflater = LayoutInflater.from(rows.context)
        shown.forEach { device ->
            rows.addView(deviceRow(inflater, rows, device, state, nameOf(device) in duplicateNames, statusLabel, callbacks))
        }
    }

    private fun deviceRow(
        inflater: LayoutInflater,
        parent: ViewGroup,
        device: BluetoothDevice,
        state: ReceiverSelectionState,
        duplicateName: Boolean,
        statusLabel: (PickerRowStatus) -> String,
        callbacks: Callbacks,
    ): View {
        val name = nameOf(device)
        val address = device.address
        // Meaningful subtitle instead of the raw MAC: the model the user confirmed for this device, else "Paired";
        // a short masked address suffix is added only to tell apart two paired devices with the same name.
        val confirmedLabel = ExternalReceiverProfile.entries
            .firstOrNull { it.prefKey == state.btDeviceProfiles[address.lowercase(Locale.ROOT)] }?.label
        val subtitle = ReceiverPickerRows.btRowSubtitle(
            confirmedModelLabel = confirmedLabel,
            pairedLabel = parent.context.getString(R.string.bt_paired),
            address = address,
            disambiguate = duplicateName,
        )
        val v = inflater.inflate(R.layout.item_receiver_picker_row, parent, false)
        v.findViewById<ImageView>(R.id.image_picker_row).setImageResource(R.drawable.ic_bluetooth_24)
        v.findViewById<TextView>(R.id.text_picker_row_title).text = name
        v.findViewById<TextView>(R.id.text_picker_row_subtitle).apply { text = subtitle; isVisible = true }
        val status = ReceiverPickerRows.btStatus(state, address)?.let { statusLabel(it) }
        v.findViewById<TextView>(R.id.text_picker_row_status).apply { text = status; isVisible = status != null }
        v.contentDescription = listOfNotNull(name, subtitle, status).joinToString(", ")
        v.setOnClickListener { callbacks.onDevice(address, name) }
        return v
    }

    private fun bluetoothAdapter(context: Context): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    /** The device's advertised name, or its address when the name is unavailable (e.g. SecurityException). */
    private fun nameOf(device: BluetoothDevice): String =
        try { device.name?.takeIf { it.isNotBlank() } ?: device.address } catch (e: SecurityException) { device.address }
}
