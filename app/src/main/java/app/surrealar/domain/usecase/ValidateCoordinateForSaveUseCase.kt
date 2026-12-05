package app.surrealar.domain.usecase

import app.surrealar.domain.coordinates.CoordinateValidator
import app.surrealar.domain.coordinates.ValidationResult
import app.surrealar.domain.model.Coordinate
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import javax.inject.Inject

/**
 * The save gate for a [Coordinate]: the single place that decides whether a coordinate may be
 * persisted. It composes the canonical [CoordinateValidator] (lat/lon bounds, the `0,0` null-island
 * default, finite altitude, non-blank name, quality warnings) with the AR model-placement checks (a
 * well-formed canonical placement record and finite anchoring metadata) so capture, manual entry, and
 * import all apply the same rules.
 *
 * Set `allowNullIsland` only on an explicit debug/test path that intentionally needs the `0,0`
 * placeholder; production callers leave it false. The returned [ValidationResult] is advisory —
 * callers decide whether to block on `errors` and surface `warnings`.
 */
class ValidateCoordinateForSaveUseCase @Inject constructor() {

    operator fun invoke(coordinate: Coordinate, allowNullIsland: Boolean = false): ValidationResult {
        val base = CoordinateValidator.validate(coordinate)
        val errors = base.errors.toMutableList()
        val warnings = base.warnings.toMutableList()

        // Re-permit the 0,0 null-island default only when a debug/test path asked for it.
        if (allowNullIsland) errors.removeAll { it.contains("0,0") }

        // Model placement columns are nullable and only set when a model is linked. The canonical
        // adjustment (quaternion + scale + translation) must be a well-formed record: a torn (partial)
        // or invalid (non-finite / non-positive-scale) placement breaks the AR transform, so it is
        // rejected rather than silently reinterpreted (§9). A fully-absent placement is allowed — the
        // renderer inherits the model default.
        when (val state = CanonicalPlacement.readColumns(
            coordinate.modelQuatW, coordinate.modelQuatX, coordinate.modelQuatY, coordinate.modelQuatZ,
            coordinate.modelAdjScale, coordinate.modelAdjEusXM, coordinate.modelAdjEusYM, coordinate.modelAdjEusZM,
        )) {
            is CanonicalPlacement.ColumnState.Incomplete ->
                errors += "Model placement is incomplete (${state.presentCount}/8 canonical columns written)"
            is CanonicalPlacement.ColumnState.Invalid ->
                errors += "Model placement is invalid: ${state.reason}"
            CanonicalPlacement.ColumnState.Absent, is CanonicalPlacement.ColumnState.Present -> Unit
        }
        // The retained anchoring metadata must be finite; a non-finite value breaks the AR transform.
        val anchoring = listOf(
            "model vertical offset" to coordinate.modelVerticalOffsetM,
            "model origin offset X" to coordinate.modelOriginOffsetXM,
            "model origin offset Y" to coordinate.modelOriginOffsetYM,
            "model origin offset Z" to coordinate.modelOriginOffsetZM,
        )
        for ((label, value) in anchoring) {
            if (value != null && !value.isFinite()) errors += "$label must be a finite number"
        }

        return ValidationResult(isValid = errors.isEmpty(), errors = errors, warnings = warnings)
    }
}
