package app.surrealar.ui.viewpoints

import android.app.Activity
import android.app.Dialog
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import app.surrealar.R
import app.surrealar.domain.model.CaptureMethod
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.CoordinateModelLink
import app.surrealar.domain.model.linkedModelId
import app.surrealar.domain.model.withModelLocationProvenance
import app.surrealar.domain.model.EmbeddedModelLocation
import app.surrealar.domain.model.Model
import app.surrealar.domain.model.ModelLocationConfidence
import app.surrealar.ui.models.ModelPickerActivity
import app.surrealar.ui.openinar.placement.withCanonicalAdjustment
import app.surrealar.ui.openinar.placement.withPlacementCleared
import app.surrealar.util.GlbGeoreferenceDetector
import io.github.pennstatecs.geokit.projection.Utm
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Dialog for editing a saved coordinate's editable fields (e.g. name/note/model link) via the
 * repository. Does not alter the measured position.
 */
class EditCoordinateDialogFragment(
    private val coordinateOrNull: Coordinate?,
    private val dbModels: List<Model> = emptyList(),
    private val onCoordinateEdited: (Coordinate) -> Unit
) : DialogFragment() {

    /**
     * Used only by Android when it rebuilds the dialog (process death, theme/dark-mode change). The
     * coordinate and callback are gone then, so the dialog closes itself instead of crashing with
     * Fragment.InstantiationException.
     */
    constructor() : this(null, emptyList(), {})

    private val coordinate: Coordinate get() = coordinateOrNull!!

    private var iconButtonRef: MaterialButton? = null
    private var editTextRef: EditText? = null
    private var placementSectionRef: View? = null

    // Preserves existing icon unless user picks a new model
    private var selectedIconKey: String = coordinateOrNull?.icon ?: ""

    // Pending location override — null means keep existing coordinate location
    private var pendingLatitude: Double? = null
    private var pendingLongitude: Double? = null
    private var pendingAltitude: Double? = null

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

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        if (coordinateOrNull == null) {
            app.surrealar.util.DiagnosticsLogger.i(app.surrealar.util.diagnostics.DiagTags.COORD,"Edit Coordinate dialog closed: recreated by the system")
            dismissAllowingStateLoss()
            return Dialog(requireContext())
        }
        val inflater = requireActivity().layoutInflater
        val view = inflater.inflate(R.layout.dialog_add_point, null)

        val nameEdit = view.findViewById<EditText>(R.id.edit_point_name)
        val noteEdit = view.findViewById<EditText>(R.id.edit_point_note)
        val iconButton = view.findViewById<MaterialButton>(R.id.button_icon)
        // Read-only saved-location summary (this dialog does not edit position).
        val locationText = view.findViewById<TextView>(R.id.text_location)
        // In the system chosen under Settings → Coordinates (falls back to stored lat/lon).
        locationText.text = runCatching {
            val svc = app.surrealar.coords.CoordinateSystemService.from(requireContext())
            val p = svc.convert(coordinate)
            "${app.surrealar.coords.CoordinateFormat.horizontal(p, latLonDecimals = 7)}\n" +
                "Height: ${app.surrealar.coords.CoordinateFormat.height(p)}\n" +
                app.surrealar.coords.CoordinateFormat.systemSummary(p)
        }.getOrElse { CoordinateDetailFormatter.locationSummary(coordinate) }

        editTextRef = nameEdit
        iconButtonRef = iconButton
        nameEdit.setText(coordinate.name)
        noteEdit.setText(coordinate.note ?: "")

        iconButton.setOnClickListener {
            modelPickerLauncher.launch(
                ModelPickerActivity.newIntent(requireContext(), "Choose a Model")
            )
        }

        // ── Model placement section (collapsed; shown only when a model is linked) ──
        val placementSection = view.findViewById<View>(R.id.section_model_placement)
        val placementHeader = view.findViewById<TextView>(R.id.header_model_placement)
        val placementBody = view.findViewById<View>(R.id.body_model_placement)
        val editScale = view.findViewById<EditText>(R.id.edit_model_scale)
        val editYaw = view.findViewById<EditText>(R.id.edit_model_yaw)
        val editPitch = view.findViewById<EditText>(R.id.edit_model_pitch)
        val editRoll = view.findViewById<EditText>(R.id.edit_model_roll)
        val editVOff = view.findViewById<EditText>(R.id.edit_model_voffset)
        val editOffX = view.findViewById<EditText>(R.id.edit_model_offx)
        val editOffY = view.findViewById<EditText>(R.id.edit_model_offy)
        val editOffZ = view.findViewById<EditText>(R.id.edit_model_offz)
        placementSectionRef = placementSection

        // The adjustment (scale/yaw/pitch/roll) is prefilled from the resolved canonical placement — the
        // coordinate's own pose if assigned, else the model default; the anchoring offsets are the
        // retained columns. Editing a field sets an absolute value; clearing it falls back to the default.
        val prefillModel = coordinate.linkedModelId?.let { id -> dbModels.firstOrNull { it.id == id } }
        val prefillPose = prefillModel?.let { CoordinateModelPlacementDetails.resolve(coordinate, it) }
        fun prefill(e: EditText?, v: Double?) { if (v != null) e?.setText(v.toString()) }
        prefill(editScale, prefillPose?.scale?.toDouble()); prefill(editYaw, prefillPose?.yawDeg?.toDouble())
        prefill(editPitch, prefillPose?.pitchDeg?.toDouble()); prefill(editRoll, prefillPose?.rollDeg?.toDouble())
        prefill(editVOff, coordinate.modelVerticalOffsetM)
        prefill(editOffX, coordinate.modelOriginOffsetXM); prefill(editOffY, coordinate.modelOriginOffsetYM)
        prefill(editOffZ, coordinate.modelOriginOffsetZM)

        // Placement origin: which model-local point aligns to the coordinate anchor. Index 0 (null)
        // is the renderer's historical CENTER behavior, so existing coordinates do not shift.
        val placementOriginSpinner = view.findViewById<Spinner>(R.id.spinner_model_placement_origin)
        val originOptions: List<Pair<String, String?>> = listOf(
            "Center of model (default)" to null,
            "Model origin (GLB 0,0,0)" to "ORIGIN",
            "Bottom center / ground contact" to "BOTTOM_CENTER",
            "Custom offset" to "CUSTOM",
        )
        placementOriginSpinner?.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, originOptions.map { it.first }
        )
        placementOriginSpinner?.setSelection(
            when (val cur = coordinate.modelPlacementOrigin) {
                null, "CENTER" -> 0
                else -> originOptions.indexOfFirst { it.second == cur }.takeIf { it >= 0 } ?: 0
            }
        )
        view.findViewById<View>(R.id.btn_snap_bottom_center)?.setOnClickListener {
            val idx = originOptions.indexOfFirst { it.second == "BOTTOM_CENTER" }
            if (idx >= 0) placementOriginSpinner?.setSelection(idx)
        }

        placementSection?.visibility = if (coordinate.linkedModelId != null) View.VISIBLE else View.GONE
        placementHeader?.setOnClickListener {
            val expand = placementBody?.visibility != View.VISIBLE
            placementBody?.visibility = if (expand) View.VISIBLE else View.GONE
            placementHeader.text = (if (expand) "▾ " else "▸ ") + "Model placement"
        }

        // Restore existing model icon on the button (new modelId column or legacy icon)
        coordinate.linkedModelId
            ?.let { id -> dbModels.firstOrNull { it.id == id } }
            ?.let { model -> applySelectedModel(model.id, model.name, model.thumbnailFilePath) }

        fun parseField(e: EditText?): Double? =
            e?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()

        return AlertDialog.Builder(requireContext())
            .setTitle(getString(R.string.edit_coordinate))
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                val name = nameEdit.text.toString().ifBlank { coordinate.name }
                val icon = selectedIconKey
                val note = noteEdit.text?.toString()?.trim()?.ifBlank { null }
                val lat = pendingLatitude ?: coordinate.latitude
                val lon = pendingLongitude ?: coordinate.longitude
                val alt = pendingAltitude ?: coordinate.altitude

                // Split the selected icon into the explicit model/built-in fields via the shared
                // compatibility helper (keeps the legacy icon column for backward compatibility).
                val linkedModelId = CoordinateModelLink.resolveModelId(null, icon)
                val builtinIconKey = CoordinateModelLink.resolveIconKey(null, null, icon)

                // Placement only applies when a model is linked; otherwise it is cleared.
                // Invalid values are dropped (→ null = use default) and the user is warned:
                // scale must be finite and > 0; angles/offsets must be finite.
                val warnings = mutableListOf<String>()
                fun scaleOf(e: EditText?): Double? = parseField(e)?.let {
                    if (it.isFinite() && it > 0.0) it else { warnings += "scale must be greater than 0"; null }
                }
                fun finiteOf(e: EditText?, label: String): Double? = parseField(e)?.let {
                    if (it.isFinite()) it else { warnings += "$label must be a number"; null }
                }
                val newScale = if (linkedModelId != null) scaleOf(editScale) else null
                val newYaw   = if (linkedModelId != null) finiteOf(editYaw, "yaw") else null
                val newPitch = if (linkedModelId != null) finiteOf(editPitch, "pitch") else null
                val newRoll  = if (linkedModelId != null) finiteOf(editRoll, "roll") else null
                val newVOff  = if (linkedModelId != null) finiteOf(editVOff, "vertical offset") else null
                val newOffX  = if (linkedModelId != null) finiteOf(editOffX, "origin offset X") else null
                val newOffY  = if (linkedModelId != null) finiteOf(editOffY, "origin offset Y") else null
                val newOffZ  = if (linkedModelId != null) finiteOf(editOffZ, "origin offset Z") else null
                val newPlacementOrigin = if (linkedModelId != null)
                    originOptions[placementOriginSpinner?.selectedItemPosition ?: 0].second else null
                if (warnings.isNotEmpty()) {
                    Toast.makeText(requireContext(), "Ignored invalid placement: ${warnings.joinToString()}", Toast.LENGTH_LONG).show()
                }

                // Placement dirty check against the current *resolved* pose (same display values used to
                // prefill, so an untouched field compares equal — a stable Float-domain comparison). A
                // model change always counts as a placement change (the pose is re-frozen to the new model).
                val linkedModel = linkedModelId?.let { id -> dbModels.firstOrNull { it.id == id } }
                val currentPose = linkedModel?.let { CoordinateModelPlacementDetails.resolve(coordinate, it) }
                val placementChanged = linkedModelId != coordinate.linkedModelId ||
                    newScale != currentPose?.scale?.toDouble() || newYaw != currentPose?.yawDeg?.toDouble() ||
                    newPitch != currentPose?.pitchDeg?.toDouble() || newRoll != currentPose?.rollDeg?.toDouble() ||
                    newVOff != coordinate.modelVerticalOffsetM || newOffX != coordinate.modelOriginOffsetXM ||
                    newOffY != coordinate.modelOriginOffsetYM || newOffZ != coordinate.modelOriginOffsetZM ||
                    newPlacementOrigin != coordinate.modelPlacementOrigin

                val changed = name != coordinate.name
                    || icon != coordinate.icon
                    || note != coordinate.note
                    || lat != coordinate.latitude
                    || lon != coordinate.longitude
                    || alt != coordinate.altitude
                    || placementChanged

                if (changed) {
                    val locationMoved = lat != coordinate.latitude || lon != coordinate.longitude || alt != coordinate.altitude
                    // Recompute the projected UTM snapshot when the position moved (e.g. "Use
                    // Model Location"); otherwise keep the existing values to avoid needless churn.
                    // Only the anchoring metadata is set here; the adjustment goes through the canonical
                    // columns below.
                    val base = coordinate.copy(
                        name = name, icon = icon, note = note,
                        modelId = linkedModelId, iconKey = builtinIconKey,
                        updatedAt = System.currentTimeMillis(),
                        modelVerticalOffsetM = newVOff,
                        modelOriginOffsetXM = newOffX, modelOriginOffsetYM = newOffY, modelOriginOffsetZM = newOffZ,
                        modelPlacementOrigin = newPlacementOrigin
                    )
                    val updated = if (locationMoved) {
                        val utm = try { Utm.forward(lat, lon) } catch (_: Exception) { null }
                        // Position now comes from the model file, so mark provenance accordingly
                        // (mirrors the Add dialog's "Use Model Location" behavior).
                        // The model position's frame/epoch are unknown: clear the capture provenance.
                        base.withModelLocationProvenance().copy(
                            latitude = lat,
                            longitude = lon,
                            altitude = alt,
                            provider = "model",
                            captureMethod = CaptureMethod.MODEL_EMBEDDED.storageValue,
                            easting = utm?.eastingM,
                            northing = utm?.northingM,
                            utmZone = utm?.zoneLabel
                        )
                    } else {
                        base
                    }
                    // B5: the edited absolute pose becomes authoritative in the canonical columns the
                    // renderer reads (the existing EUS move is preserved); unlinking clears every
                    // placement column. A null scale/angle field falls back to the model default.
                    val placed = if (linkedModel != null)
                        updated.withCanonicalAdjustment(linkedModel, newScale, newYaw, newPitch, newRoll)
                    else updated.withPlacementCleared()
                    // §7: withCanonicalAdjustment returns null when the stored canonical record is torn or
                    // invalid — editing would silently overwrite the fault with a valid-looking pose and
                    // drop the unreadable move translation. Surface it and leave the record for repair.
                    if (placed == null) {
                        Toast.makeText(
                            requireContext(),
                            "Stored model placement is corrupt; reset or reassign the model before editing its placement.",
                            Toast.LENGTH_LONG,
                        ).show()
                    } else {
                        onCoordinateEdited(placed)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
    }

    // ── Model selection + embedded-location detection ──────────────────────────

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

    /** Prefers the import-time embedded origin; falls back to detection for older models. */
    private suspend fun resolveEmbeddedLocation(model: Model?): EmbeddedModelLocation? {
        model ?: return null
        if (model.embeddedLatitude != null && model.embeddedLongitude != null) {
            return EmbeddedModelLocation(
                latitude = model.embeddedLatitude,
                longitude = model.embeddedLongitude,
                altitudeMeters = model.embeddedAltitudeM,
                confidence = ModelLocationConfidence.HIGH,
                source = "GLB_POSITION_WGS_LIKE"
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
        val altStr = embedded.altitudeMeters?.let {
            app.surrealar.coords.CoordinateSystemService.from(requireContext()).lengthText(it, 2)
        } ?: "—"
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

        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Model Location Detected")
            .setMessage(message)
            .setPositiveButton("Use Model Location") { _, _ ->
                pendingLatitude = embedded.latitude
                pendingLongitude = embedded.longitude
                pendingAltitude = embedded.altitudeMeters
                applySelectedModel(modelId, modelName, thumbnailPath)
            }
            .setNegativeButton("Use Current Coordinate") { _, _ ->
                applySelectedModel(modelId, modelName, thumbnailPath)
            }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun applySelectedModel(modelId: String, name: String?, thumbnailPath: String?) {
        selectedIconKey = CoordinateModelLink.toLegacyIcon(modelId)
        // A model is now linked → reveal the placement section.
        placementSectionRef?.visibility = View.VISIBLE
        val button = iconButtonRef ?: return
        button.text = name ?: "Selected model"

        if (thumbnailPath.isNullOrBlank()) {
            button.icon = null
            return
        }

        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                try {
                    val file = File(thumbnailPath)
                    if (file.exists()) BitmapFactory.decodeFile(thumbnailPath) else null
                } catch (e: Exception) {
                    app.surrealar.util.DiagnosticsLogger.w(app.surrealar.util.diagnostics.DiagTags.MODEL, "Model thumbnail decode failed screen=editCoordinate", e)
                    null
                }
            }
            if (bmp != null) {
                iconButtonRef?.iconTint = null
                iconButtonRef?.icon = bmp.toDrawable(resources)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        editTextRef?.clearFocus()
        editTextRef = null
        iconButtonRef = null
        placementSectionRef = null
    }

    override fun onDetach() {
        super.onDetach()
        editTextRef = null
    }
}
