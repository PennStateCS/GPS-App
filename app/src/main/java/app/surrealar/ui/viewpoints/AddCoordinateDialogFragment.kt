package app.surrealar.ui.viewpoints

import android.Manifest
import app.surrealar.coords.frameToken
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import app.surrealar.BuildConfig
import app.surrealar.domain.coordinates.CoordinateValidator
import app.surrealar.domain.model.CaptureMethod
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.surrealar.R
import app.surrealar.domain.repository.CoordinateRepository
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.withModelLocationProvenance
import app.surrealar.domain.model.CoordinateFactory
import app.surrealar.domain.model.CoordinateModelLink
import app.surrealar.domain.model.EmbeddedModelLocation
import app.surrealar.domain.model.LocationSourceType
import app.surrealar.domain.model.Model
import app.surrealar.domain.model.ModelLocationConfidence
import app.surrealar.domain.repository.SettingsRepository
import app.surrealar.gnss.bus.FixSwitchboard
import io.github.pennstatecs.geokit.gnss.capture.AveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.capture.GnssCaptureSettings
import app.surrealar.gnss.source.SourceSettings
import io.github.pennstatecs.geokit.gnss.capture.toAveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.resolvePolicy
import app.surrealar.ui.capture.CaptureViewModel
import app.surrealar.util.DiagnosticsLogger
import app.surrealar.util.diagnostics.DiagTags
import app.surrealar.ui.models.ModelPickerActivity
import app.surrealar.util.GlbGeoreferenceDetector
import io.github.pennstatecs.geokit.projection.Utm
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

/** Default coordinate marker color (app primary blue). */
private const val DEFAULT_COORDINATE_COLOR = 0xFF155DA8.toInt()

/**
 * Dialog for creating a coordinate from a live GNSS/internal fix or manual entry. Capture is gated on
 * a real position and altitude; it never enables Save with a fabricated 0.0 altitude.
 */
@AndroidEntryPoint
class AddCoordinateDialogFragment(
    private var dbModels: List<Model> = emptyList(),
    private var onPointAdded: (Coordinate) -> Unit
) : DialogFragment() {

    /**
     * Used only by Android when it rebuilds the dialog (theme/dark-mode, font size or locale change, process death).
     * The caller's models and callback are gone then: the host re-attaches them ([bindHost]) and a running occupation
     * continues (its CaptureViewModel is retained across the recreation). Without a host (process death, no host
     * fragment) the dialog closes itself in onStart instead of saving nowhere.
     */
    constructor() : this(emptyList(), {}) { recreatedBySystem = true }

    private var recreatedBySystem = false
    private var hostBound = false

    /** Re-attaches the host's model list and save callback after the system recreated this dialog. */
    fun bindHost(models: List<Model>, onPointAdded: (Coordinate) -> Unit) {
        dbModels = models
        this.onPointAdded = onPointAdded
        hostBound = true
    }

    /** The model list the dialog currently offers. */
    fun currentModels(): List<Model> = dbModels

    @Inject lateinit var fixSwitchboard: FixSwitchboard
    @Inject lateinit var coordinateSystemService: app.surrealar.coords.CoordinateSystemService
    @Inject lateinit var settingsRepo: SettingsRepository
    @Inject lateinit var sourceSettings: SourceSettings
    @Inject lateinit var coordinateRepository: CoordinateRepository
    @Inject lateinit var validateForSave: app.surrealar.domain.usecase.ValidateCoordinateForSaveUseCase

    private val captureVm: CaptureViewModel by viewModels()

    // Throttle for wrong-provider live-preview diagnostics.
    private var lastCaptureIgnoreLogMs = 0L

    // ── View refs ─────────────────────────────────────────────────────────────
    private var nameEdit: EditText? = null
    private var noteEdit: EditText? = null
    private var sectionInternal: View? = null
    private var locationText: TextView? = null
    private var sectionExternal: View? = null
    private var tvRequirements: TextView? = null
    private var tvSamplingStatus: TextView? = null
    private var progressCapture: ProgressBar? = null
    private var tvElapsed: TextView? = null
    private var tvSamples: TextView? = null
    private var tvFixStatus: TextView? = null
    private var tvAccuracy: TextView? = null
    private var tvAccuracyNote: TextView? = null
    private var tvHdop: TextView? = null
    private var tvSatsUsed: TextView? = null
    private var tvDetails: TextView? = null
    private var btnModel: MaterialButton? = null
    private var btnSave: MaterialButton? = null
    private var btnRestart: MaterialButton? = null
    private var tvPositionReference: TextView? = null

    // ── State ─────────────────────────────────────────────────────────────────
    private var selectedIconKey: String? = null
    private var capturePolicy: AveragingPolicy? = null
    /** Name of the preset the current capture uses (for the rules line). */
    private var capturePresetLabel: String? = null
    private var isExternalMode = false
    /** False until the selected source has been read; live/session updates wait for it. */
    private var modeResolved = false

    /** Most recent live fix, so the status line can reflect current quality between accepted epochs. */
    private var lastLiveFix: Fix? = null

    // Internal GPS capture state (only used when isExternalMode == false)
    private var latitude = 0.0
    private var longitude = 0.0
    /** Altitude for a model-embedded location; null until one is known (never a fabricated 0.0). */
    private var altitude: Double? = null
    private var providerStr = "fused"
    private var rtkStatusStr: String? = null
    private var satsUsedVal: Int? = null
    private var satsVisibleVal: Int? = null
    private var hdopVal: Double? = null
    private var vDopVal: Double? = null
    private var pDopVal: Double? = null
    private var hAccVal: Double? = null
    private var vAccVal: Double? = null
    private var correctionSourceStr: String? = null
    private var correctionAgeSeconds: Double? = null
    private var correctionStationIdStr: String? = null
    private var speedMpsVal: Double? = null
    private var courseDegVal: Double? = null
    private var timestampSourceStr: String? = null
    private var multipathIndexVal: Double? = null
    private var altitudeMslVal: Double? = null
    private var geoidSeparationVal: Double? = null
    private var crsEpsgVal: Int? = 4326
    private var captureMethodStr: String? = null
    private var stdLatVal: Double? = null
    private var stdLonVal: Double? = null
    private var stdAltVal: Double? = null
    private var capturedTimestampMs = System.currentTimeMillis()

    private val modelPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data ?: return@registerForActivityResult
            val id = data.getStringExtra(ModelPickerActivity.EXTRA_SELECTED_MODEL_ID)
                ?: return@registerForActivityResult
            val name = data.getStringExtra(ModelPickerActivity.EXTRA_SELECTED_MODEL_NAME)
            val thumbnailPath = data.getStringExtra(ModelPickerActivity.EXTRA_SELECTED_THUMBNAIL_PATH)
            onModelSelected(id, name, thumbnailPath)
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NORMAL, 0)
    }

    override fun onStart() {
        super.onStart()
        if (recreatedBySystem && !hostBound) {
            // Host fragments create their views before any fragment starts, so a host that will re-attach has done so.
            DiagnosticsLogger.i(DiagTags.CAPTURE, "Add Coordinate dialog closed: recreated by the system without a host")
            dismissAllowingStateLoss()
            return
        }
        if (recreatedBySystem) {
            recreatedBySystem = false
            DiagnosticsLogger.i(DiagTags.CAPTURE, "Add Coordinate dialog restored after recreation state=${captureVm.state.value::class.simpleName}")
        }
        // DialogFragment with onCreateView() defaults to an overly-narrow wrap_content width.
        // Compute the same effective width that MaterialAlertDialogBuilder uses: ~82% of screen
        // width on phones, capped at 560 dp on larger screens.
        val dm = resources.displayMetrics
        val maxPx = (560 * dm.density).toInt()
        val widthPx = minOf((dm.widthPixels * 0.82f).toInt(), maxPx)
        dialog?.window?.setLayout(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.dialog_capture_coordinate, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        dialog?.setTitle("Capture Coordinate")

        nameEdit          = view.findViewById(R.id.edit_point_name)
        noteEdit          = view.findViewById(R.id.edit_point_note)
        sectionInternal   = view.findViewById(R.id.section_internal)
        locationText      = view.findViewById(R.id.text_location)
        sectionExternal   = view.findViewById(R.id.section_external)
        tvRequirements    = view.findViewById(R.id.text_capture_requirements)
        tvSamplingStatus  = view.findViewById(R.id.text_sampling_status)
        progressCapture   = view.findViewById(R.id.progress_capture)
        tvElapsed         = view.findViewById(R.id.text_elapsed)
        tvSamples         = view.findViewById(R.id.text_samples)
        tvFixStatus       = view.findViewById(R.id.text_fix_status)
        tvAccuracy        = view.findViewById(R.id.text_accuracy)
        tvAccuracyNote    = view.findViewById(R.id.text_accuracy_note)
        tvHdop            = view.findViewById(R.id.text_hdop)
        tvSatsUsed        = view.findViewById(R.id.text_sats_used)
        tvDetails         = view.findViewById(R.id.text_details)
        btnModel          = view.findViewById(R.id.button_model)
        btnSave           = view.findViewById(R.id.btn_save)
        btnRestart        = view.findViewById(R.id.btn_restart_capture)
        tvPositionReference = view.findViewById(R.id.text_position_reference)

        // GNSS Status report over the capture dialog (display only: the capture keeps running underneath).
        view.findViewById<View>(R.id.btn_capture_gnss_status)?.setOnClickListener {
            (activity as? app.surrealar.ui.toolbar.report.GnssStatusHost)?.openGnssStatusReport()
        }

        // After the app stopped a capture: start a fresh occupation with the same mode and saved rules.
        btnRestart?.setOnClickListener {
            if (!modeResolved) return@setOnClickListener
            DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture restarted by the user after an interruption")
            btnRestart?.visibility = View.GONE
            if (isExternalMode) startExternalAveraging() else startInternalAveraging()
        }

        // Prefill point name from settings
        viewLifecycleOwner.lifecycleScope.launch {
            val coordSettings = settingsRepo.coordinateDisplaySettings.first()
            val prefix = coordSettings.defaultNamePrefix
            val proposedName = if (coordSettings.autoIncrementNames) {
                val names = withContext(Dispatchers.IO) {
                    runCatching { coordinateRepository.getAllCoordinatesList().map { it.name } }.getOrDefault(emptyList())
                }
                PointNameSuggester.next(prefix, names)
            } else {
                prefix
            }
            nameEdit?.setText(proposedName)
        }

        // Model picker
        btnModel?.setOnClickListener {
            modelPickerLauncher.launch(
                ModelPickerActivity.newIntent(requireContext(), "Choose a Model")
            )
        }

        view.findViewById<MaterialButton>(R.id.btn_cancel)?.setOnClickListener {
            captureVm.cancel()
            dismissAllowingStateLoss()
        }

        btnSave?.setOnClickListener { handleSave() }

        // Determine source. Capture MODE follows the user's selected source; BOTH modes are averaged
        // captures using the saved GNSS Capture preset (separate internal / external rules)
        // and share the averaging UI. Provider filtering (averaging input and live preview) keeps the
        // other source's fixes out, so e.g. an External capture started while the receiver is still
        // reconnecting shows a waiting state instead of internal data.
        viewLifecycleOwner.lifecycleScope.launch {
            val sourceSetting = runCatching {
                settingsRepo.locationSource.first()
            }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                DiagnosticsLogger.w(DiagTags.CAPTURE, "Capture source read failed: using default source=INTERNAL", it)
            }.getOrDefault(LocationSourceType.INTERNAL)
            val activeProvider = sourceSettings.activeProvider.value

            isExternalMode = sourceSetting != LocationSourceType.INTERNAL
            modeResolved = true

            DiagnosticsLogger.i(DiagTags.CAPTURE,
                "Capture opened selectedSource=$sourceSetting activeProvider=$activeProvider " +
                    "mode=${if (isExternalMode) "EXTERNAL" else "INTERNAL"}")

            sectionInternal?.visibility = View.GONE
            sectionExternal?.visibility = View.VISIBLE
            if (isExternalMode) {
                // Either external transport is already streaming; only show "waiting" when neither is active yet.
                val externalActive = activeProvider == SourceSettings.ProviderChoice.EXTERNAL_TCP ||
                    activeProvider == SourceSettings.ProviderChoice.EXTERNAL_BT
                if (!externalActive) {
                    DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture waiting for external receiver data activeProvider=$activeProvider")
                    showExternalWaiting()
                }
                startExternalAveraging()
            } else {
                startInternalAveraging()
            }
        }

        // Observe session state for the averaging UI (both modes)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                captureVm.state.collect { state ->
                    if (modeResolved) updateExternalUi(state)
                }
            }
        }

        // Capture stopped by the app (receiver datum or GNSS source changed mid-occupation): say so.
        // Nothing from it can be saved; the message stays until a new capture starts.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                captureVm.interruption.collect { message ->
                    btnRestart?.visibility = if (message == null) View.GONE else View.VISIBLE
                    if (message == null) return@collect
                    tvSamplingStatus?.text = message
                    btnSave?.isEnabled = false
                    if (isAdded) Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                }
            }
        }

        // RS4 / RS4 Pro: which point the averaged positions are (antenna or the receiver's compensated pole tip),
        // plus the occupation's standing warning (e.g. RS4 with "Compensated NMEA output" Unknown). The warning has
        // no dismiss: it stays for the whole occupation and the completed result.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                kotlinx.coroutines.flow.combine(captureVm.positionReference, captureVm.referenceWarning, captureVm.heightInvalidNow) { ref, warning, heightInvalid ->
                    listOfNotNull(
                        warning?.let { "⚠ $it" },
                        if (heightInvalid) "⚠ ${app.surrealar.ui.capture.CaptureHeightGate.INVALID_STATUS}" else null,
                        ref?.let {
                            "Position: ${app.surrealar.receiver.tilt.TiltStatusText.referenceLabel(it)}. " +
                                app.surrealar.receiver.tilt.TiltStatusText.referenceExplanation(it, null)
                        },
                    ).joinToString("\n").ifEmpty { null }
                }.collect { text -> setOptionalText(tvPositionReference, text) }
            }
        }

        // Live fix quality + waiting reasons. Driven by currentFix (current-provider-only, cleared on
        // switch / lost signal). Only fixes from the selected mode's provider are shown — a null or
        // other-provider fix shows "Waiting for … GNSS data", never the other source's coordinates.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                fixSwitchboard.currentFix.collect { fix ->
                    if (!modeResolved) return@collect
                    // A replay fix is never the capture's live fix (it is never averaged into a saved point either);
                    // it must not show as the external-mode live position.
                    val matchesMode = fix != null && fix.provider != Provider.REPLAY &&
                        (fix.provider == Provider.INTERNAL) == !isExternalMode
                    if (!matchesMode) {
                        if (fix != null) logCaptureIgnore("wrong-provider")
                        showExternalWaiting()
                    } else {
                        updateLiveFix(fix!!)
                    }
                }
            }
        }
    }

    /** "external" / "internal" for status text. */
    private val modeWord: String get() = if (isExternalMode) "external" else "internal"

    /**
     * Shows the waiting state without overwriting a completed result. Used when no fix from the
     * selected mode's provider is available yet (acquiring, receiver reconnecting, signal lost).
     */
    private fun showExternalWaiting() {
        if (captureVm.state.value is ObservationSession.State.Complete) return
        lastLiveFix = null
        tvSamplingStatus?.text = captureVm.interruption.value ?: "Waiting for $modeWord GNSS data"
        tvFixStatus?.text = "—"
        clearPositionQuality()
    }

    /** Throttled (≤ once / 10 s) debug trace for fixes the capture preview dropped (expected while switching). */
    private fun logCaptureIgnore(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastCaptureIgnoreLogMs >= 10_000L) {
            lastCaptureIgnoreLogMs = now
            DiagnosticsLogger.d(DiagTags.CAPTURE) { "Capture preview ignored fix reason=$reason" }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Cancel any running session when the dialog is dismissed, but not when the activity is only being recreated
        // (configuration change): the retained CaptureViewModel keeps averaging and the restored dialog shows it.
        if (cancelsCaptureOnDestroyView(activity?.isChangingConfigurations == true, captureVm.state.value)) {
            captureVm.cancel()
        }
        nameEdit = null; noteEdit = null; locationText = null
        sectionInternal = null; sectionExternal = null
        tvRequirements = null
        tvSamplingStatus = null; progressCapture = null
        tvElapsed = null; tvSamples = null; tvFixStatus = null; tvAccuracy = null
        tvAccuracyNote = null; tvHdop = null; tvSatsUsed = null; tvDetails = null
        btnModel = null; btnSave = null; btnRestart = null; tvPositionReference = null
    }

    // ── External GNSS averaging ───────────────────────────────────────────────

    private fun startExternalAveraging() = startAveraging(internal = false)

    /**
     * Internal (device GNSS) capture: an averaged session over internal fixes from the GNSS feed,
     * using the saved preset's internal policy. Averaging removes single-epoch jumps and per-fix
     * jitter and yields a measured spread; the saved point is the mean, like external captures.
     */
    private fun startInternalAveraging() {
        val fine = ActivityCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (!fine) {
            tvSamplingStatus?.text = getString(R.string.location_permission_required)
            btnSave?.isEnabled = false
            return
        }
        startAveraging(internal = true)
    }

    /**
     * Resolves the policy ONCE from the saved preset (Settings → GNSS Capture) and uses that same
     * policy for both the on-screen rules and the session, so they can never disagree.
     */
    private fun startAveraging(internal: Boolean) {
        viewLifecycleOwner.lifecycleScope.launch {
            val settings = runCatching { settingsRepo.gnssCaptureSettings.first() }.onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                DiagnosticsLogger.w(DiagTags.CAPTURE, "Capture policy read failed: using default", it)
            }.getOrDefault(GnssCaptureSettings())
            val policy = settings.resolvePolicy(internal)
            capturePolicy = policy
            capturePresetLabel = settings.preset.label
            renderCaptureRequirements(policy)
            captureVm.start(policy, internal)
        }
    }

    /**
     * Fills the capture-requirements summary from the active [policy] (display only — it never
     * changes capture rules): preset, minimum time, accepted fixes, required quality, precision
     * target, and timeout. The quality clause is omitted when no minimum is enforced.
     */
    private fun renderCaptureRequirements(policy: AveragingPolicy) {
        val qualityClause =
            if (policy.requiredMinStatus.name == "NONE") ""
            else " · ${shortFix(policy.requiredMinStatus.name)}+"
        val precisionClause = policy.horizontalPrecisionTargetM
            ?.let { " · spread ≤ ${formatMeters(it)}" } ?: ""
        val presetClause = capturePresetLabel?.let { "$it · " } ?: ""
        tvRequirements?.text =
            "Rules: $presetClause${policy.minDurationSec} sec min · ${policy.minSamples} fixes$qualityClause" +
                "$precisionClause · ${policy.maxDurationSec} sec timeout"
    }

    /** Metres with cm precision below 1 m ("0.02 m"), one decimal above ("1.5 m"). */
    private fun formatMeters(m: Double): String =
        if (m < 1.0) String.format(Locale.US, "%.2f m", m) else String.format(Locale.US, "%.1f m", m)

    /**
     * Drives the session-progress parts of the external UI: progress bar, Time row,
     * Fixes row, the Save button, and the terminal (Complete / Paused) status text.
     *
     * The current fix-quality row, accuracy row, and the live "waiting for…" status are
     * owned by [updateLiveFix] / [refreshExternalStatus] so they reflect the most recent
     * fix even between accepted epochs.
     */
    private fun updateExternalUi(state: ObservationSession.State) {
        // Internal "Use Model Location" replaced the averaged capture; don't let the (cancelled)
        // session's state disable Save or overwrite the status.
        if (!isExternalMode && captureMethodStr == CaptureMethod.MODEL_EMBEDDED.storageValue) return
        val policy = capturePolicy ?: AveragingPolicy()
        when (state) {
            is ObservationSession.State.Capturing -> {
                val elapsed = state.elapsedSec
                val samples = state.samples
                val timeComplete = elapsed >= policy.minDurationSec
                val fixesComplete = samples >= policy.minSamples

                // Overall progress reaches 100% only when BOTH requirements are met,
                // so elapsed time can never overfill the bar on its own.
                val timeProgress = if (policy.minDurationSec > 0)
                    (elapsed.toFloat() / policy.minDurationSec).coerceIn(0f, 1f) else 1f
                val fixProgress = if (policy.minSamples > 0)
                    (samples.toFloat() / policy.minSamples).coerceIn(0f, 1f) else 1f
                // While waiting only on the precision target, hold just short of 100 % so the bar
                // never claims "done" before the spread is within the target.
                val pct = (min(timeProgress, fixProgress) * 100).roundToInt()
                val target = policy.horizontalPrecisionTargetM
                val precisionMet = target == null || (state.spreadHorizontalM?.let { it <= target } == true)
                progressCapture?.progress = if (precisionMet) pct else pct.coerceAtMost(95)

                // Compact grid cells: "18 / 25 sec", "7 / 10".
                tvElapsed?.text = "$elapsed / ${policy.minDurationSec} sec"
                tvSamples?.text = "$samples / ${policy.minSamples}"

                btnSave?.isEnabled = false
                refreshExternalStatus()
            }
            is ObservationSession.State.Complete -> {
                progressCapture?.progress = 100
                val result = state.result
                val elapsedSec = Duration.between(result.startedAt, result.endedAt).seconds
                tvElapsed?.text = "$elapsedSec sec"
                tvSamples?.text = "${result.samples}"
                tvFixStatus?.text = shortFix(result.rtkStatus?.name ?: "")
                // CaptureResult.hAccM/vAccM are AccuracyEstimator output (receiver-reported when the
                // receiver supplied GST, otherwise a DOP/UERE estimate); the result says which, for the last
                // accepted epoch (not the latest live fix, which can be a rejected one).
                val hReported = result.hAccReported
                val vReported = result.vAccReported
                renderPositionQuality(
                    reportedHM = if (hReported) result.hAccM else null,
                    estimatedHM = if (hReported) null else result.hAccM,
                    reportedVM = if (vReported) result.vAccM else null,
                    estimatedVM = if (vReported) null else result.vAccM,
                    hdop = result.hdop, satsUsed = result.satsUsed, diffAgeS = result.diffAgeS,
                    spreadHM = result.spreadHorizontalM, spreadVM = result.spreadVerticalM,
                )
                // Maximum sampling time is a safety timeout, not a "force complete". Save Point is
                // enabled ONLY when both minimum sampling time and minimum accepted fixes were met.
                // A timed-out, under-sampled capture shows the timeout message and keeps Save
                // disabled — it is never silently saved.
                if (state.requirementsMet) {
                    tvSamplingStatus?.text = "Ready to save"
                    btnSave?.isEnabled = true
                } else {
                    // Say WHICH requirement was missed: fixes, or the precision target.
                    val target = policy.horizontalPrecisionTargetM
                    val spread = result.spreadHorizontalM
                    val missedPrecision = target != null && result.samples >= policy.minSamples &&
                        (spread == null || spread > target)
                    tvSamplingStatus?.text = if (missedPrecision)
                        "Timed out · spread ±${spread?.let { formatMeters(it) } ?: "—"} (spread target ±${formatMeters(target!!)})" +
                            " · try again or choose another preset"
                    else
                        "Timed out · ${result.samples}/${policy.minSamples} fixes" + heightExcludedSuffix() + sessionExcludedSuffix() + " · try again or adjust settings"
                    btnSave?.isEnabled = false
                }
            }
            is ObservationSession.State.Paused -> {
                tvSamplingStatus?.text =
                    if (state.reason == ObservationSession.TIMEOUT_NO_ACCEPTED_FIXES)
                        "Timed out · no accepted fixes" + heightExcludedSuffix() + sessionExcludedSuffix() + " · try again or choose another preset"
                    else
                        "Receiver error — check connection and try again."
                btnSave?.isEnabled = false
            }
            is ObservationSession.State.Idle -> {
                btnSave?.isEnabled = false
                refreshExternalStatus()
            }
        }
    }

    /**
     * Observes the live fix stream to keep the current fix-quality and accuracy rows
     * up to date, and to refresh the blocking-reason status line.
     */
    private fun updateLiveFix(fix: Fix) {
        lastLiveFix = fix
        // Once the session is Complete the rows show the final averaged result; don't overwrite.
        if (captureVm.state.value is ObservationSession.State.Complete) return

        val policy = capturePolicy
        val current = shortFix(fix.rtkStatus.name)
        // When the current fix is below the required minimum, make the gap explicit.
        tvFixStatus?.text =
            if (policy != null && !fix.rtkStatus.meetsOrExceeds(policy.requiredMinStatus))
                "$current · need ${shortFix(policy.requiredMinStatus.name)}"
            else
                current
        // Live values are receiver-reported (GST); the app does not estimate during the live preview.
        renderPositionQuality(
            reportedHM = fix.hAccM, estimatedHM = null,
            reportedVM = fix.vAccM, estimatedVM = null,
            hdop = fix.hDop, satsUsed = fix.satsUsed, diffAgeS = fix.diffAgeS,
        )

        refreshExternalStatus()
    }

    /**
     * Recomputes the single most relevant "why can't I save yet" line from the current
     * session progress and the latest live fix.
     *
     * Priority while capturing:
     *  - time done but fixes short  → "Waiting for N more accepted fix(es)"
     *  - fixes done but time short  → "Waiting for minimum sampling time"
     *  - both still short           → current rejection reason, else "Sampling…"
     *
     * Complete and Paused own their own status text and are left untouched.
     */
    private fun refreshExternalStatus() {
        // A stopped capture keeps its "Capture stopped: ..." message.
        captureVm.interruption.value?.let { tvSamplingStatus?.text = it; return }
        val policy = capturePolicy ?: return
        val fix = lastLiveFix
        val reason: String = when (val state = captureVm.state.value) {
            is ObservationSession.State.Capturing -> {
                val timeComplete = state.elapsedSec >= policy.minDurationSec
                val fixesComplete = state.samples >= policy.minSamples
                val remaining = (policy.minSamples - state.samples).coerceAtLeast(0)
                val target = policy.horizontalPrecisionTargetM
                when {
                    timeComplete && fixesComplete && target != null ->
                        "Waiting for spread · ±${state.spreadHorizontalM?.let { formatMeters(it) } ?: "—"}" +
                            " (spread target ±${formatMeters(target)})"
                    timeComplete && !fixesComplete ->
                        "Waiting for $remaining more accepted ${if (remaining == 1) "fix" else "fixes"}"
                    !timeComplete && fixesComplete ->
                        "Waiting for minimum sampling time"
                    else ->
                        fix?.let { qualityWaitReason(it, policy) } ?: "Sampling $modeWord GNSS fixes…"
                }
            }
            is ObservationSession.State.Idle ->
                fix?.let { qualityWaitReason(it, policy) }
                    ?: if (fix == null) "Waiting for current $modeWord GNSS fix" else "No accepted fixes yet"
            else -> return  // Complete / Paused set their own status
        }
        tvSamplingStatus?.text = reason + sessionExcludedSuffix()
    }

    /**
     * Returns why [fix] is currently being rejected by [policy], or null if it would be
     * accepted (all gates pass). Used to explain why no fixes are being collected yet.
     */
    private fun qualityWaitReason(fix: Fix, policy: AveragingPolicy): String? {
        return when(io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.rejection(fix,policy)) {
            io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.Rejection.POSITION -> "Waiting for a valid position"
            io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.Rejection.RTK -> "Waiting for required fix quality: ${shortFix(policy.requiredMinStatus.name)}"
            io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.Rejection.CORRECTIONS -> "Waiting for fresh correction data"
            io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.Rejection.HEIGHT -> "Waiting for ellipsoidal height"
            io.github.pennstatecs.geokit.gnss.capture.CaptureAdmission.Rejection.VERTICAL_ACCURACY -> "Waiting for valid vertical accuracy"
            null -> null
        }
    }

    /** Short, toolbar-style fix quality label (delegates to the shared formatter). */
    private fun shortFix(status: String): String =
        app.surrealar.gnss.format.GnssStatusFormatter.formatCaptureFixStatus(status)

    /**
     * Updates the position-quality rows (display only). Horizontal accuracy is labeled reported vs
     * estimated by the caller passing the receiver-reported value and/or an already-computed estimate;
     * this method never estimates. Optional rows are hidden when their value is unavailable.
     */
    private fun renderPositionQuality(
        reportedHM: Double?, estimatedHM: Double?,
        reportedVM: Double?, estimatedVM: Double?,
        hdop: Double?, satsUsed: Int?, diffAgeS: Double?,
        /** Measured spread of the averaged samples (completed captures only). */
        spreadHM: Double? = null, spreadVM: Double? = null,
    ) {
        val h = PositionQualityFormatter.horizontalAccuracy(reportedHM, estimatedHM)
        // Grid cells stay single-line; "—" when unavailable so they never grow the card.
        tvAccuracy?.text = PositionQualityFormatter.horizontalAccuracyCompact(reportedHM, estimatedHM)
        tvSatsUsed?.text = satsUsed?.toString() ?: "—"
        tvHdop?.text = hdop?.let { PositionQualityFormatter.dop(it) } ?: "—"

        // Lower-priority values share one optional line, shown only when present.
        val details = buildList {
            // How tightly the averaged samples clustered — measured, not receiver-reported.
            if (spreadHM != null) {
                add("Spread H ±${String.format(Locale.US, "%.2f", spreadHM)} m" +
                    (spreadVM?.let { " / V ±${String.format(Locale.US, "%.2f", it)} m" } ?: ""))
            }
            PositionQualityFormatter.verticalAccuracy(reportedVM, estimatedVM)?.let { add("V $it") }
            PositionQualityFormatter.correctionAgeSec(diffAgeS)?.let { add("Corr $it") }
        }
        setOptionalText(tvDetails, details.takeIf { it.isNotEmpty() }?.joinToString("  ·  "))

        // Short note only when horizontal accuracy is estimated or unavailable.
        tvAccuracyNote?.visibility =
            if (h.source == PositionQualityFormatter.AccuracySource.REPORTED) View.GONE else View.VISIBLE
    }

    /** Sets [view] text and shows it, or hides it when [text] is null. */
    private fun setOptionalText(view: TextView?, text: String?) {
        if (text == null) {
            view?.visibility = View.GONE
        } else {
            view?.text = text
            view?.visibility = View.VISIBLE
        }
    }

    /** Resets the position-quality grid to the "no fix yet" placeholder. */
    private fun clearPositionQuality() {
        tvAccuracy?.text = "—"
        tvSatsUsed?.text = "—"
        tvHdop?.text = "—"
        tvDetails?.visibility = View.GONE
        tvAccuracyNote?.visibility = View.GONE
    }

    // ── Save ──────────────────────────────────────────────────────────────────

    /** True while the unconfirmed-reference acknowledgment dialog is open (one at a time). */
    private var referenceAckDialogShowing = false

    /** True while the unconfirmed-Bluetooth-model acknowledgment dialog is open (one at a time). */
    private var modelAckDialogShowing = false

    /** Timeout suffix naming epochs excluded for an invalid receiver vertical accuracy (e.g. 999 m), if any. */
    private fun sessionExcludedSuffix(): String {
        val counts = captureVm.sessionRejectionCounts()
        if (counts.isEmpty()) return ""
        val detail = counts.entries.sortedWith(compareByDescending<Map.Entry<String,Long>> { it.value }.thenBy { it.key })
            .joinToString(", ") { (reason,n) ->
                val label = when(reason) {
                    "POSITION" -> "invalid position"
                    "RTK" -> "fix quality"
                    "CORRECTIONS" -> "missing or stale corrections"
                    "HEIGHT" -> "height unavailable"
                    "VERTICAL_ACCURACY" -> "invalid vertical accuracy"
                    "STALE" -> "stale observation"
                    "HOST_ADMISSION" -> "final admission refused"
                    else -> "other"
                }
                "$label: $n"
            }
        return " · session exclusions: $detail"
    }

    private fun heightExcludedSuffix(): String {
        val n = captureVm.heightExcludedEpochs.value
        return if (n > 0) " · $n epoch(s) excluded: receiver height invalid (vertical accuracy marker, e.g. 999 m)" else ""
    }

    private fun handleSave() {
        val name = nameEdit?.text?.toString()?.ifBlank { "Unnamed Coordinate" } ?: "Unnamed Coordinate"
        val note = noteEdit?.text?.toString()?.trim()?.ifBlank { null }

        // Split the (legacy) selected icon into the explicit model/built-in fields. The legacy
        // `icon` column is still written for backward compatibility until Stage 4 flips consumers.
        val rawIcon = selectedIconKey
        val linkedModelId = CoordinateModelLink.resolveModelId(null, rawIcon)
        val builtinIconKey = CoordinateModelLink.resolveIconKey(null, null, rawIcon)
        val legacyIcon = rawIcon ?: ""

        // Internal mode can instead save a model's embedded location ("Use Model Location"); every
        // other capture — internal or external — saves the averaged session result.
        val useModelLocation = !isExternalMode && captureMethodStr == CaptureMethod.MODEL_EMBEDDED.storageValue
        if (!useModelLocation) {
            val completedState = captureVm.state.value as? ObservationSession.State.Complete ?: return
            // Guard: never persist a timed-out, under-sampled capture (max sampling time reached
            // before the minimums were met). The Save button is already disabled in that case;
            // this is defense-in-depth so an incomplete capture can never be silently saved.
            if (!completedState.requirementsMet) {
                DiagnosticsLogger.w(DiagTags.CAPTURE, "Capture save blocked: requirements not met, capture timed out")
                return
            }
            viewLifecycleOwner.lifecycleScope.launch {
                // Unconfirmed position reference (RS4 with "Compensated NMEA output" Unknown, or an unreadable
                // profile): ask first; "Save as unconfirmed" acknowledges (this occupation only) and saves again.
                if (isExternalMode && captureVm.referenceAcknowledgmentNeeded()) {
                    captureVm.unconfirmedReferenceWarning()?.let { showUnconfirmedReferenceDialog(it) }
                    return@launch
                }
                // Unconfirmed Bluetooth model (no per-device confirmation): ask first; "Save with default offset"
                // acknowledges (this occupation only) and saves again. Independent of the reference ack above.
                if (isExternalMode && captureVm.modelAcknowledgmentNeeded()) {
                    showUnconfirmedModelDialog()
                    return@launch
                }
                // Settings as they were when this capture STARTED (antenna height edited mid-capture
                // must not change a point measured with the old pole).
                val snap = captureVm.settingsAtStart()
                val receiver = snap?.receiver ?: run {
                    // The antenna/pole settings couldn't be read (the snapshot read logged why).
                    // Saving with 0 m would store the antenna height as the ground mark: refuse.
                    DiagnosticsLogger.e(DiagTags.CAPTURE, "Capture save blocked: antenna offset unavailable mode=${if (isExternalMode) "EXTERNAL" else "INTERNAL"}",
                        IllegalStateException("receiver settings unavailable in capture snapshot"))
                    if (isAdded) Toast.makeText(requireContext(), getString(R.string.capture_antenna_offset_unavailable), Toast.LENGTH_LONG).show()
                    return@launch
                }
                // Settings → antenna (pole) height for the antenna that produced the fixes, subtracted
                // so the stored altitude is the ground mark, not the antenna.
                // External: pole height to the bottom of the receiver + the model's phase-centre offset.
                // RS4 / RS4 Pro receiver-compensated pole tip: 0, the receiver already applied its own pole height
                // (never subtracted twice); otherwise the unchanged pole height + phase-centre offset.
                val antennaHeightM = if (isExternalMode) captureVm.externalAntennaOffsetM(snap)
                    else receiver.internalAntennaHeightM
                // Receiver identity: the selected profile's label (e.g. "Emlid Reach RS4"), the same stable value the
                // Capture screen stores. An unconfirmed Bluetooth model stores the DEFAULT label (the offset applied).
                val sourceDevice = if (!isExternalMode) "Internal GPS" else captureVm.externalSourceDeviceLabel(snap)

                // The real external transport that stamped the averaged fixes (boundExternalProvider), so a Bluetooth
                // capture that began while the live provider still read INTERNAL is not mislabelled as TCP. The datum
                // does not depend on the transport (storedDatumEpsg ignores it), only the stored provenance does.
                val externalProvider = captureVm.occupationExternalProvider(snap)
                // Record the datum the averaged position is in (internal GNSS → WGS84; external per
                // Settings → Coordinates → External receiver datum) so it is converted correctly later.
                val coordSettings = snap?.coordinateSystemSettings
                    ?: app.surrealar.settings.model.CoordinateSystemSettings()
                val datumEpsg = coordinateSystemService.storedDatumEpsg(
                    if (isExternalMode) externalProvider else Provider.INTERNAL, coordSettings)
                val coordinate = CoordinateFactory.fromCaptureResult(
                    id            = UUID.randomUUID().toString(),
                    name          = name,
                    note          = note,
                    color         = DEFAULT_COORDINATE_COLOR,
                    iconId        = legacyIcon,
                    provider      = if (isExternalMode) externalProvider else Provider.INTERNAL,
                    result        = completedState.result,
                    captureMethod = if (isExternalMode) captureVm.externalCaptureMethod(CaptureMethod.EXTERNAL_GNSS.storageValue)
                        else CaptureMethod.INTERNAL_GPS.storageValue,
                    sourceDevice  = sourceDevice,
                    modelId       = linkedModelId,
                    iconKey       = builtinIconKey,
                    antennaHeightM = antennaHeightM,
                    crsEpsg       = datumEpsg,
                    // Provenance only (the feed already normalised to WGS84): the receiver datum that
                    // normalised every averaged fix (a datum change mid-occupation stops the capture);
                    // null when not an external receiver capture.
                    receiverFrame = if (isExternalMode) captureVm.occupationReceiverDatum()?.frameToken() else null
                )
                if (persistIfValid(coordinate)) {
                    if (isExternalMode) captureVm.noteSavedPoint(coordinate.id)
                    dismissAllowingStateLoss()
                }
            }
        } else {
            // Model-embedded location: the model's own coordinates, not an antenna measurement, so
            // no antenna height is subtracted.
            val altitude = altitude ?: run {
                DiagnosticsLogger.w(DiagTags.CAPTURE, "Capture save blocked: model location has no altitude")
                return
            }
            val utm = try { Utm.forward(latitude, longitude) } catch (_: Exception) { null }
            val coordinate = Coordinate(
                id                  = UUID.randomUUID().toString(),
                name                = name,
                latitude            = latitude,
                longitude           = longitude,
                altitude            = altitude,
                timestamp           = capturedTimestampMs,
                icon                = legacyIcon,
                color               = DEFAULT_COORDINATE_COLOR,
                provider            = providerStr,
                rtkStatus           = rtkStatusStr,
                satsUsed            = satsUsedVal,
                satsVisible         = satsVisibleVal,
                hdop                = hdopVal,
                vDop                = vDopVal,
                pDop                = pDopVal,
                horizontalAccuracyM = hAccVal,
                verticalAccuracyM   = vAccVal,
                correctionSource    = correctionSourceStr,
                correctionAgeS      = correctionAgeSeconds,
                correctionStationId = correctionStationIdStr,
                speedMps            = speedMpsVal,
                courseDeg           = courseDegVal,
                timestampSource     = timestampSourceStr,
                multipathIndex      = multipathIndexVal,
                altitudeMsl         = altitudeMslVal,
                geoidSeparationM    = geoidSeparationVal,
                crsEpsg             = crsEpsgVal,
                easting             = utm?.eastingM,
                northing            = utm?.northingM,
                utmZone             = utm?.zoneLabel,
                note                = note,
                captureMethod       = captureMethodStr,
                stdLatM             = stdLatVal,
                stdLonM             = stdLonVal,
                stdAltM             = stdAltVal,
                // v10 explicit model association + audit timestamps
                modelId             = linkedModelId,
                iconKey             = builtinIconKey,
                renderEnabled       = true,
                createdAt           = capturedTimestampMs,
                updatedAt           = capturedTimestampMs
            )
            // Clear the old measurement metadata first, then retain only the UTM snapshot
            // computed from this replacement model location (not the previous observation).
            val modelCoordinate = coordinate.withModelLocationProvenance().copy(
                easting = utm?.eastingM, northing = utm?.northingM, utmZone = utm?.zoneLabel)
            if (persistIfValid(modelCoordinate)) dismissAllowingStateLoss()
        }
    }

    /**
     * Save-time acknowledgment for an unconfirmed position reference ([CaptureViewModel.unconfirmedReferenceWarning]).
     * "Save as unconfirmed" acknowledges for this occupation and saves (captureMethod
     * EXTERNAL_GNSS_REFERENCE_UNCONFIRMED, antenna reduction applied); "Open receiver settings" discards the result
     * (it was classified under the Unknown setting, so it must be captured again) and opens Settings → Receiver;
     * "Cancel" keeps the dialog and the completed result.
     */
    private fun showUnconfirmedReferenceDialog(warning: String) {
        if (!isAdded || referenceAckDialogShowing) return   // a double tap on Save must not open two dialogs / save twice
        referenceAckDialogShowing = true
        DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture save needs acknowledgment: position reference unconfirmed")
        MaterialAlertDialogBuilder(requireContext())
            .setOnDismissListener { referenceAckDialogShowing = false }
            .setTitle(CaptureViewModel.REFERENCE_ACK_TITLE)
            .setMessage(CaptureViewModel.referenceAckMessage(warning))
            .setPositiveButton(R.string.capture_reference_save_unconfirmed) { _, _ ->
                captureVm.acknowledgeUnconfirmedReference()
                handleSave()
            }
            .setNeutralButton(R.string.capture_reference_open_settings) { _, _ ->
                DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture discarded to open receiver settings (position reference unconfirmed)")
                val activity = activity as? app.surrealar.MainActivity
                captureVm.cancel()
                dismissAllowingStateLoss()
                activity?.openReceiverDetails()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Save-time acknowledgment for an unconfirmed Bluetooth receiver model ([CaptureViewModel.modelAcknowledgmentNeeded]).
     * A Bluetooth receiver can't self-identify, so without a per-device confirmation the antenna phase-centre offset is
     * the default (not vouched for). "Save with default offset" acknowledges for this occupation and saves; "Open
     * receiver settings" discards the result and opens Settings → Receiver to set the model (it is remembered per
     * device); "Cancel" keeps the dialog and the completed result. The capture itself is NOT discarded unless the user
     * leaves to set the model (the applied offset does not depend on the model choice until a new capture).
     */
    private fun showUnconfirmedModelDialog() {
        if (!isAdded || modelAckDialogShowing) return   // a double tap on Save must not open two dialogs / save twice
        modelAckDialogShowing = true
        DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture save needs acknowledgment: Bluetooth receiver model unconfirmed")
        MaterialAlertDialogBuilder(requireContext())
            .setOnDismissListener { modelAckDialogShowing = false }
            .setTitle(CaptureViewModel.MODEL_ACK_TITLE)
            .setMessage(CaptureViewModel.modelAckMessage())
            .setPositiveButton(R.string.capture_model_save_default) { _, _ ->
                captureVm.acknowledgeUnconfirmedModel()
                handleSave()
            }
            .setNeutralButton(R.string.capture_reference_open_settings) { _, _ ->
                DiagnosticsLogger.i(DiagTags.CAPTURE, "Capture discarded to open receiver settings (Bluetooth model unconfirmed)")
                val activity = activity as? app.surrealar.MainActivity
                captureVm.cancel()
                dismissAllowingStateLoss()
                activity?.openReceiverDetails()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Validates [coordinate] and forwards it when valid (returns true). When invalid, shows a
     * user-friendly message, disables Save, and keeps the dialog open (returns false) so an
     * invalid coordinate — out-of-range, NaN, 0,0, or bad model placement — can never be persisted.
     *
     * Delegates to the shared [app.surrealar.domain.usecase.ValidateCoordinateForSaveUseCase] (the
     * same gate the capture use case uses) rather than checking rules inline, so the dialog path and
     * the capture path stay consistent and placement checks (scale > 0, finite offsets) are applied.
     */
    private fun persistIfValid(coordinate: Coordinate): Boolean {
        val validation = validateForSave(coordinate)
        if (!validation.isValid) {
            val msg = validation.errors.firstOrNull() ?: "Invalid coordinate"
            DiagnosticsLogger.w(DiagTags.CAPTURE, "Capture save blocked by validation: ${validation.errors.joinToString("; ")}")
            if (isAdded) Toast.makeText(requireContext(), "Can't save: $msg", Toast.LENGTH_LONG).show()
            btnSave?.isEnabled = false
            return false
        }
        onPointAdded(coordinate)
        return true
    }

    // ── Model selection + embedded-location detection ─────────────────────────

    private fun onModelSelected(modelId: String, name: String?, thumbnailPath: String?) {
        lifecycleScope.launch {
            val model = dbModels.firstOrNull { it.id == modelId }
            val embedded = resolveEmbeddedLocation(model)
            if (embedded != null) {
                showModelLocationDialog(embedded, modelId, name, thumbnailPath)
            } else {
                applySelectedModel(modelId, name, thumbnailPath)
            }
        }
    }

    /**
     * Resolves a model's embedded geographic origin: prefers the value captured at import
     * (georeferenced GLBs are reprojected on import, erasing the in-file signal), and falls
     * back to on-the-fly detection for models imported before that was stored.
     */
    private suspend fun resolveEmbeddedLocation(model: Model?): EmbeddedModelLocation? {
        model ?: return null
        if (model.embeddedLatitude != null && model.embeddedLongitude != null) {
            return EmbeddedModelLocation(
                latitude      = model.embeddedLatitude,
                longitude     = model.embeddedLongitude,
                altitudeMeters = model.embeddedAltitudeM,
                confidence    = ModelLocationConfidence.HIGH,
                source        = "GLB_POSITION_WGS_LIKE"
            )
        }
        val fp = model.filePath
        if (fp.isBlank()) return null
        return withContext(Dispatchers.IO) { GlbGeoreferenceDetector.detect(File(fp)) }
    }

    private fun showModelLocationDialog(
        embedded: EmbeddedModelLocation,
        modelId: String,
        modelName: String?,
        thumbnailPath: String?
    ) {
        // A model without an altitude takes the current fix's ellipsoidal height (said so below);
        // with no live height either, "Use Model Location" is not offered.
        val resolvedAlt = ModelAltitudeResolver.resolve(embedded.altitudeMeters, lastLiveFix?.altEllipsoidalM)
        val altStr = when (resolvedAlt?.source) {
            ModelAltitudeResolver.Source.MODEL -> coordinateSystemService.lengthText(resolvedAlt.altitudeM, 2)
            ModelAltitudeResolver.Source.CURRENT_FIX ->
                "— (not in model; current GNSS height ${coordinateSystemService.lengthText(resolvedAlt.altitudeM, 2)} will be used)"
            null -> "— (not in model, and no live GNSS height yet)"
        }
        val confidenceNote = when (embedded.confidence) {
            ModelLocationConfidence.HIGH   -> ""
            ModelLocationConfidence.MEDIUM -> "\n(Confidence: medium)"
            ModelLocationConfidence.LOW    -> "\n(Confidence: low)"
        }
        val message = String.format(
            Locale.US,
            "This model appears to contain an embedded location:\n\n" +
                "Latitude:  %.7f\nLongitude: %.7f\nAltitude:  %s%s\n\n" +
                "How would you like to place it?",
            embedded.latitude, embedded.longitude, altStr, confidenceNote
        )
        if (!isAdded || activity == null) return
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Model Location Detected")
            .setMessage(message)
        if (resolvedAlt != null) builder.setPositiveButton("Use Model Location") { _, _ ->
                latitude = embedded.latitude
                longitude = embedded.longitude
                val altitude = resolvedAlt.altitudeM
                this.altitude = altitude
                providerStr = "model"
                captureMethodStr = CaptureMethod.MODEL_EMBEDDED.storageValue
                // Model files carry WGS84; shown in the user's system and height reference.
                locationText?.text = runCatching {
                    val p = coordinateSystemService.convertWgs84(latitude, longitude, altitude, System.currentTimeMillis())
                    "From model: ${app.surrealar.coords.CoordinateFormat.horizontal(p, latLonDecimals = 7)} · " +
                        app.surrealar.coords.CoordinateFormat.height(p)
                }.getOrElse { String.format(Locale.US, "From model: %.7f, %.7f, %.2f m", latitude, longitude, altitude) } +
                    if (resolvedAlt.source == ModelAltitudeResolver.Source.CURRENT_FIX)
                        "\nHeight from the current GNSS fix (the model has none)" else ""
                // Internal mode: the model's location replaces the averaged capture — stop the
                // session, show the chosen location, and allow Save.
                if (!isExternalMode) {
                    captureVm.cancel()
                    captureVm.clearInterruption()   // a stale "capture stopped" note no longer applies
                    sectionInternal?.visibility = View.VISIBLE
                    tvSamplingStatus?.text = "Using the model's embedded location"
                    btnSave?.isEnabled = true
                }
                applySelectedModel(modelId, modelName, thumbnailPath)
            }
        builder
            .setNegativeButton("Use Current Coordinate") { _, _ ->
                applySelectedModel(modelId, modelName, thumbnailPath)
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun applySelectedModel(modelId: String, name: String?, thumbnailPath: String?) {
        selectedIconKey = CoordinateModelLink.toLegacyIcon(modelId)
        val button = btnModel ?: return
        button.text = name ?: "Selected model"
        if (thumbnailPath.isNullOrBlank()) {
            button.icon = null
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    val file = File(thumbnailPath)
                    if (file.exists()) BitmapFactory.decodeFile(thumbnailPath) else null
                } catch (e: Exception) {
                    DiagnosticsLogger.w(DiagTags.MODEL, "Model thumbnail decode failed screen=addCoordinate", e)
                    null
                }
            }
            if (bmp != null) {
                btnModel?.iconTint = null
                btnModel?.icon = bmp.toDrawable(resources)
            }
        }
    }

    internal companion object {
        /**
         * Whether destroying the dialog's view cancels the occupation: yes when the dialog is really closing and the
         * capture has not completed; never while the activity is only being recreated (configuration change), so the
         * retained CaptureViewModel keeps averaging.
         */
        fun cancelsCaptureOnDestroyView(changingConfigurations: Boolean, state: ObservationSession.State): Boolean =
            !changingConfigurations && state !is ObservationSession.State.Complete
    }
}
