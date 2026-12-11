package app.surrealar.ui.settings.receiver

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.surrealar.R
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.receiver.selection.ConnectRequest
import app.surrealar.receiver.selection.ConnectStart
import app.surrealar.receiver.selection.NetworkScanState
import app.surrealar.receiver.selection.ReceiverSelectionState
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.DiagTags
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.progressindicator.CircularProgressIndicator
import kotlinx.coroutines.launch

/**
 * "Choose receiver" (Phase 5 + Bluetooth): Tablet GNSS, then one External receiver section whose transport — Wi-Fi/TCP
 * or Bluetooth — is chosen by a Material 3 segmented control with equal prominence. The TCP tab shows the Emlid scan,
 * previously connected receivers and "Connect manually…"; the Bluetooth tab shows paired receivers inline
 * ([BluetoothPickerSection]). Switching the tab only re-renders the list — it never connects or disconnects. Every
 * connect goes through the app-scoped [app.surrealar.receiver.selection.ReceiverConnectionController] (test before
 * switch for TCP; validate-by-connecting for Bluetooth), so opening or dismissing the sheet never disconnects anything.
 * A running capture is confirmed before switching. Half-expanded on compact widths, expanded and at most 640 dp wide
 * from 840 dp.
 */
class ReceiverPickerSheet : BottomSheetDialogFragment() {

    private lateinit var deps: ReceiverUiDeps
    private var rows: LinearLayout? = null
    private var autoScanDone = false
    private var lastItems: List<PickerItem>? = null
    private var lastBtKey: Any? = null

    /** The transport tab currently shown. Null until the first render picks the saved transport. */
    private var selectedTransport: PickerTransport? = null
    private var btShowAll = false
    private var btDenied = false
    private var btPermissionAsked = false

    private val requestConnect = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded) return@registerForActivityResult
        if (!granted) btDenied = true
        lastBtKey = null // the BT section's permission state changed: force it to rebuild
        render(deps.connection.state.value)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deps = ReceiverUiDeps.from(requireContext())
        autoScanDone = savedInstanceState?.getBoolean(KEY_AUTO_SCANNED) ?: false
        selectedTransport = savedInstanceState?.getString(KEY_TRANSPORT)?.let { runCatching { PickerTransport.valueOf(it) }.getOrNull() }
        btShowAll = savedInstanceState?.getBoolean(KEY_BT_SHOW_ALL) ?: false
        btDenied = savedInstanceState?.getBoolean(KEY_BT_DENIED) ?: false
        btPermissionAsked = savedInstanceState?.getBoolean(KEY_BT_ASKED) ?: false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_AUTO_SCANNED, autoScanDone)
        selectedTransport?.let { outState.putString(KEY_TRANSPORT, it.name) }
        outState.putBoolean(KEY_BT_SHOW_ALL, btShowAll)
        outState.putBoolean(KEY_BT_DENIED, btDenied)
        outState.putBoolean(KEY_BT_ASKED, btPermissionAsked)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.sheet_receiver_picker, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        rows = view.findViewById(R.id.picker_rows)
        val connection = deps.connection
        // Open on the saved transport (TCP unless a Bluetooth receiver is configured).
        if (selectedTransport == null) selectedTransport = ReceiverPickerRows.initialTransport(connection.state.value)
        // Scan on open only for an Emlid profile: a Generic NMEA user never triggers the Emlid sweep implicitly.
        if (!autoScanDone) {
            autoScanDone = true
            val s = connection.state.value
            if (ReceiverPickerRows.autoScan(s) && s.scan !is NetworkScanState.Scanning) connection.scanNetwork()
        }
        maybeRequestBtPermission()
        render(connection.state.value)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                connection.state.collect { render(it) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Returning from Android/Bluetooth settings can change permission or the adapter state without changing the
        // selection state, so refresh the Bluetooth section (no-op on the TCP tab).
        if (selectedTransport == PickerTransport.BLUETOOTH && rows != null) {
            lastBtKey = null
            render(deps.connection.state.value)
        }
    }

    override fun onDestroyView() {
        rows = null
        lastItems = null
        lastBtKey = null
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        val d = dialog as? BottomSheetDialog ?: return
        val sheet = d.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet) ?: return
        val density = resources.displayMetrics.density
        BottomSheetBehavior.from(sheet).apply {
            maxWidth = (MAX_WIDTH_DP * density).toInt()
            if (resources.configuration.screenWidthDp >= EXPANDED_FROM_DP) {
                skipCollapsed = true
                state = BottomSheetBehavior.STATE_EXPANDED
            } else {
                isFitToContents = false
                halfExpandedRatio = 0.6f
                state = BottomSheetBehavior.STATE_HALF_EXPANDED
            }
        }
    }

    // ───────────────────────────── rendering ─────────────────────────────

    private fun render(s: ReceiverSelectionState) {
        val container = rows ?: return
        val transport = selectedTransport ?: ReceiverPickerRows.initialTransport(s).also { selectedTransport = it }
        val items = ReceiverPickerRows.build(s, transport)
        // The Bluetooth section is Context/permission-bound (not fully in the pure item model), so key it separately.
        val btKey = if (transport == PickerTransport.BLUETOOTH) btRenderKey(s) else null
        // Rebuild only when something shown changed (keeps TalkBack focus on unrelated state updates).
        if (items == lastItems && btKey == lastBtKey && container.childCount > 0) return
        lastItems = items
        lastBtKey = btKey
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        for (item in items) {
            container.addView(when (item) {
                is PickerItem.Header -> header(inflater, container, item)
                is PickerItem.Tablet -> row(inflater, container, getString(R.string.receiver_source_tablet),
                    getString(R.string.picker_tablet_subtitle), item.status, R.drawable.ic_satellite_24) { onTablet() }
                is PickerItem.TransportTabs -> transportTabs(inflater, container, item)
                is PickerItem.Scan -> scanRow(inflater, container, item)
                is PickerItem.Scanned -> row(inflater, container, item.receiver.label,
                    "${item.receiver.host}:${item.receiver.port} · ${item.receiver.description}", item.status,
                    R.drawable.ic_satellite_24) {
                    connect(ConnectRequest(item.receiver.host, item.receiver.port,
                        // The discovered name (hostname), not the IP fallback, as the saved name.
                        name = item.receiver.label.takeIf { it != item.receiver.host }.orEmpty()))
                }
                is PickerItem.Recent -> recentRow(inflater, container, item)
                PickerItem.RecentEmpty -> (inflater.inflate(R.layout.item_receiver_picker_header, container, false) as TextView).apply {
                    setText(R.string.picker_recent_none)
                    setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                    isFocusable = true
                }
                PickerItem.Manual -> row(inflater, container, getString(R.string.picker_manual),
                    getString(R.string.picker_manual_subtitle), null, R.drawable.ic_edit_24) { openManual() }
                PickerItem.BluetoothSection -> bluetoothSection(inflater, container, s)
            })
        }
    }

    private fun header(inflater: LayoutInflater, parent: ViewGroup, h: PickerItem.Header): View =
        (inflater.inflate(R.layout.item_receiver_picker_header, parent, false) as TextView).apply {
            setText(when (h.section) {
                PickerItem.Section.TABLET -> R.string.picker_section_tablet
                PickerItem.Section.EXTERNAL -> R.string.picker_section_external
                PickerItem.Section.NETWORK -> R.string.picker_section_network
                PickerItem.Section.RECENT -> R.string.picker_section_recent
            })
        }

    /**
     * The external-transport segmented control (Wi-Fi/TCP ↔ Bluetooth, equal prominence). The connected transport (if
     * any) is marked for TalkBack via a "connected" content description. Choosing a tab only re-renders the list below
     * ([selectedTransport]); it never connects or disconnects. The programmatic [MaterialButtonToggleGroup.check] runs
     * before the listener is attached, so it raises no spurious switch.
     */
    private fun transportTabs(inflater: LayoutInflater, parent: ViewGroup, item: PickerItem.TransportTabs): View {
        val v = inflater.inflate(R.layout.item_receiver_transport_tabs, parent, false)
        val group = v.findViewById<MaterialButtonToggleGroup>(R.id.toggle_receiver_transport)
        val tcp = v.findViewById<MaterialButton>(R.id.btn_transport_tcp)
        val bt = v.findViewById<MaterialButton>(R.id.btn_transport_bluetooth)
        transportCd(tcp, R.string.picker_transport_tcp, item.connected == PickerTransport.TCP)
        transportCd(bt, R.string.picker_transport_bluetooth, item.connected == PickerTransport.BLUETOOTH)
        group.check(if (item.selected == PickerTransport.BLUETOOTH) R.id.btn_transport_bluetooth else R.id.btn_transport_tcp)
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val picked = if (checkedId == R.id.btn_transport_bluetooth) PickerTransport.BLUETOOTH else PickerTransport.TCP
            if (picked == selectedTransport) return@addOnButtonCheckedListener
            selectedTransport = picked
            btShowAll = false
            lastItems = null
            lastBtKey = null
            maybeRequestBtPermission()
            // Re-render after this dispatch returns, so the toggle group isn't rebuilt mid-callback.
            rows?.post { if (isAdded) render(deps.connection.state.value) }
        }
        return v
    }

    private fun transportCd(button: MaterialButton, labelRes: Int, connectedHere: Boolean) {
        button.contentDescription =
            if (connectedHere) getString(R.string.picker_transport_connected_cd, getString(labelRes)) else null
    }

    private fun bluetoothSection(inflater: LayoutInflater, parent: ViewGroup, s: ReceiverSelectionState): View {
        val section = inflater.inflate(R.layout.item_receiver_bluetooth_section, parent, false) as ViewGroup
        BluetoothPickerSection.render(
            context = requireContext(),
            section = section,
            state = s,
            showingAll = btShowAll,
            deniedOnce = btDenied,
            // After a flat denial the system suppresses the prompt and shouldShowRationale is false: send to settings.
            canRequestAgain = shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT),
            statusLabel = ::statusText,
            callbacks = btCallbacks,
        )
        return section
    }

    private val btCallbacks = object : BluetoothPickerSection.Callbacks {
        override fun onDevice(address: String, name: String) = onBtDeviceSelected(address, name)
        override fun onShowAll() {
            btShowAll = true
            lastBtKey = null
            render(deps.connection.state.value)
        }
        override fun onShowReceiversOnly() {
            btShowAll = false
            lastBtKey = null
            render(deps.connection.state.value)
        }
        override fun onRequestPermission() {
            btPermissionAsked = true
            requestConnect.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
        override fun onOpenAppSettings() = openAppSettings()
        override fun onOpenBluetoothSettings() = openBluetoothSettings()
    }

    private fun row(
        inflater: LayoutInflater, parent: ViewGroup, title: String, subtitle: String?, status: PickerRowStatus?,
        icon: Int, onClick: () -> Unit,
    ): View {
        val v = inflater.inflate(R.layout.item_receiver_picker_row, parent, false)
        v.findViewById<ImageView>(R.id.image_picker_row).setImageResource(icon)
        v.findViewById<TextView>(R.id.text_picker_row_title).text = title
        v.findViewById<TextView>(R.id.text_picker_row_subtitle).apply { text = subtitle; isVisible = !subtitle.isNullOrEmpty() }
        val st = v.findViewById<TextView>(R.id.text_picker_row_status)
        val statusText = status?.let { statusText(it) }
        st.isVisible = statusText != null
        st.text = statusText
        v.contentDescription = listOfNotNull(title, subtitle, statusText).joinToString(", ")
        v.setOnClickListener { onClick() }
        return v
    }

    private fun recentRow(inflater: LayoutInflater, parent: ViewGroup, item: PickerItem.Recent): View {
        val r = item.receiver
        val title = r.name ?: r.host
        val model = r.model?.let { getString(R.string.picker_recent_model, it) }
            ?: item.profile?.let { getString(R.string.picker_recent_profile, it.label) }
        val last = if (r.lastConnectedMs > 0) getString(R.string.picker_last_connected,
            DateUtils.getRelativeTimeSpanString(r.lastConnectedMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)) else null
        val subtitle = listOfNotNull("${r.host}:${r.port}", model, last).joinToString("\n")
        val v = row(inflater, parent, title, subtitle, item.status, R.drawable.ic_satellite_24) {
            // M6: no profile (keep the stored profile and its origin). Passing the recent entry's profile would save
            // it as the user's choice; identification sets the right one once the receiver reports its model.
            connect(ConnectRequest(r.host, r.port, profile = null, name = r.name.orEmpty()))
        }
        v.findViewById<MaterialButton>(R.id.btn_picker_row_forget).apply {
            isVisible = true
            contentDescription = getString(R.string.picker_forget_cd, title)
            setOnClickListener {
                val connection = deps.connection
                lifecycleScope.launch {
                    try { connection.forgetRecent(r) } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        DiagnosticsLogger.w(DiagTags.RECEIVER, "Forget recent receiver failed", e)
                    }
                }
            }
        }
        return v
    }

    private fun scanRow(inflater: LayoutInflater, parent: ViewGroup, item: PickerItem.Scan): View {
        val v = inflater.inflate(R.layout.item_receiver_picker_scan, parent, false)
        val progress = v.findViewById<CircularProgressIndicator>(R.id.progress_picker_scan)
        val text = v.findViewById<TextView>(R.id.text_picker_scan)
        val button = v.findViewById<MaterialButton>(R.id.btn_picker_scan)
        val scanning = item.scan is NetworkScanState.Scanning
        progress.isVisible = scanning
        button.isEnabled = !scanning
        button.setText(if (item.scan is NetworkScanState.Done) R.string.picker_rescan else R.string.picker_scan)
        text.text = when (val sc = item.scan) {
            NetworkScanState.Idle -> getString(R.string.picker_scan_hint)
            NetworkScanState.Scanning -> getString(R.string.picker_scanning)
            is NetworkScanState.Failed -> sc.message
            is NetworkScanState.Done -> {
                val ago = getString(R.string.picker_last_scanned,
                    DateUtils.getRelativeTimeSpanString(sc.atMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS))
                if (sc.results.isEmpty()) "${getString(R.string.picker_scan_none)}\n$ago" else ago
            }
        }
        button.setOnClickListener { deps.connection.scanNetwork(emlidScan = true) }
        return v
    }

    private fun statusText(s: PickerRowStatus): String = when (s) {
        PickerRowStatus.InUse -> getString(R.string.picker_status_in_use)
        PickerRowStatus.Connected -> getString(R.string.picker_status_connected)
        PickerRowStatus.Connecting -> getString(R.string.picker_status_connecting)
        PickerRowStatus.Reconnecting -> getString(R.string.picker_status_reconnecting)
        PickerRowStatus.Unavailable -> getString(R.string.picker_status_unavailable)
        PickerRowStatus.Selected -> getString(R.string.picker_status_selected)
        PickerRowStatus.Testing -> getString(R.string.picker_status_testing)
        PickerRowStatus.NotFoundInScan -> getString(R.string.picker_status_not_found)
        is PickerRowStatus.Failed -> getString(R.string.picker_status_failed, ReceiverUi.shortReason(requireContext(), s.error))
    }

    /** What the Bluetooth section renders from: a re-render is forced whenever any of these change. */
    private fun btRenderKey(s: ReceiverSelectionState): Any = listOf(
        s.connType, s.savedBtAddress, s.btLink, s.activeProvider, s.selectedSource,
        btShowAll, btDenied, BluetoothPickerSection.hasConnectPermission(requireContext()),
    )

    // ───────────────────────────── actions ─────────────────────────────

    private fun onTablet() {
        val connection = deps.connection
        val s = connection.state.value
        if (s.selectedSource == LocationSourceType.INTERNAL && !s.busy) return
        val go = {
            connection.selectInternal("picker")
            ReceiverUi.ensureLocationService(requireContext().applicationContext)
        }
        if (s.captureActive && s.selectedSource == LocationSourceType.EXTERNAL) {
            ReceiverConfirmDialog.show(this, ReceiverConfirmDialog.Action.SELECT_TABLET, R.string.receiver_switch_tablet_confirm_message)
        } else go()
    }

    private fun connect(request: ConnectRequest) {
        startConnect(this, deps, request)
    }

    /**
     * Part V: connect a paired Bluetooth receiver. Goes through the app-scoped
     * [app.surrealar.receiver.selection.ReceiverConnectionController.connectBluetooth] — a running capture is confirmed
     * first; validation is by connecting (there is no TCP-style pre-connect probe).
     */
    private fun onBtDeviceSelected(address: String, name: String) {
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

    /** M5: one manual dialog only (tag check + showNow, so a double tap finds the first one). */
    private fun openManual() {
        showOnce(parentFragmentManager, ManualReceiverDialog.TAG) { ManualReceiverDialog() }
    }

    /** Requests BLUETOOTH_CONNECT once when the Bluetooth tab opens without it (API 31+); never nags after a denial. */
    private fun maybeRequestBtPermission() {
        if (selectedTransport != PickerTransport.BLUETOOTH) return
        if (BluetoothPickerSection.hasConnectPermission(requireContext())) return
        if (btDenied || btPermissionAsked) return
        btPermissionAsked = true
        requestConnect.launch(Manifest.permission.BLUETOOTH_CONNECT)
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
        const val TAG = "ReceiverPickerSheet"
        private const val KEY_AUTO_SCANNED = "auto_scanned"
        private const val KEY_TRANSPORT = "transport"
        private const val KEY_BT_SHOW_ALL = "bt_show_all"
        private const val KEY_BT_DENIED = "bt_denied"
        private const val KEY_BT_ASKED = "bt_asked"
        const val MAX_WIDTH_DP = 640
        const val EXPANDED_FROM_DP = 840

        /**
         * Starts a test-before-switch connect and handles the synchronous answer: a running capture is confirmed
         * first ([ReceiverConfirmDialog]: "Switching receivers stops the current capture"), which then connects with
         * confirmCaptureStop (and, with [dismissAfterConfirm], closes [fragment]). Returns the first answer.
         */
        internal fun startConnect(
            fragment: androidx.fragment.app.Fragment, deps: ReceiverUiDeps, request: ConnectRequest,
            dismissAfterConfirm: Boolean = false,
            onStarted: () -> Unit = {},
        ): ConnectStart {
            val connection = deps.connection
            val start = connection.connect(request)
            when (start) {
                ConnectStart.NEEDS_CAPTURE_CONFIRMATION -> ReceiverConfirmDialog.show(fragment,
                    ReceiverConfirmDialog.Action.CONNECT, request = request, dismissParent = dismissAfterConfirm)
                ConnectStart.STARTED -> {
                    ReceiverUi.ensureLocationService(fragment.requireContext().applicationContext)
                    onStarted()
                }
                ConnectStart.DUPLICATE_IGNORED, ConnectStart.ALREADY_ACTIVE -> onStarted()
                ConnectStart.INVALID, ConnectStart.NOTHING_SAVED -> Unit
            }
            return start
        }

        /**
         * M5: shows the dialog / sheet made by [create] under [tag] unless one is already there (or the state is
         * saved). showNow commits synchronously, so a second tap in the same frame finds the first. True = showing.
         */
        internal fun showOnce(
            fm: androidx.fragment.app.FragmentManager, tag: String, create: () -> androidx.fragment.app.DialogFragment,
        ): Boolean {
            if (fm.findFragmentByTag(tag) != null) return true
            if (fm.isStateSaved) return false
            create().showNow(fm, tag)
            return true
        }
    }
}
