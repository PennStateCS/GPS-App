package io.github.pennstatecs.geokit.geoid

import io.github.pennstatecs.geokit.status.ProductStatus

/**
 * What a caller can do with a geoid model, read from the model itself (never from assumptions):
 *
 * - known: [info] (identity, [GeoidModelInfo.dataVersion], [GeoidModelInfo.coverage], provenance) — metadata
 *   alone says nothing about data;
 * - verified implementation: [status] is not [ProductStatus.UNAVAILABLE];
 * - data supplied: [dataSupplied] is true only when the caller passed a model instance ([of]); its current
 *   [availability] then says whether the data is loaded, partial or failed (a supplied model can still have
 *   missing tiles);
 * - available at a location: [coversLocation], when a location was given (area of definition only: a covered
 *   point can still lack a tile);
 * - requires beta opt-in: [requiresBetaOptIn].
 */
public data class GeoidModelCapability(
    val info: GeoidModelInfo,
    val dataSupplied: Boolean,
    val availability: GeoidAvailability?,
    val coversLocation: Boolean?,
) {
    /** The model's product status. */
    public val status: ProductStatus get() = info.status

    /** True when the implementation is verified (legacy or beta). */
    public val isVerified: Boolean get() = status != ProductStatus.UNAVAILABLE

    /** True for a [ProductStatus.VERIFIED_BETA] model (opt-in only, always labelled beta, never a default). */
    public val requiresBetaOptIn: Boolean get() = status == ProductStatus.VERIFIED_BETA

    /**
     * True when the model may be offered: verified, data supplied, not [GeoidAvailability.FAILED], and covering
     * the location if one was given. Beta models additionally need the caller's opt-in ([requiresBetaOptIn]).
     */
    public val usable: Boolean
        get() = isVerified && dataSupplied && availability != GeoidAvailability.FAILED && coversLocation != false

    public companion object {
        /**
         * A model only known by its metadata (e.g. `Geoid2022Model.INFO`): [dataSupplied] false, availability and
         * coverage unknown. Never reports data as installed.
         */
        public fun known(info: GeoidModelInfo): GeoidModelCapability = GeoidModelCapability(info, false, null, null)

        /**
         * A model the caller supplies: its [GeoidModel.availability] (does not load data) and, when both
         * [latDeg] and [lonDeg] are given, [GeoidModel.covers] at that point.
         */
        public fun of(model: GeoidModel, latDeg: Double? = null, lonDeg: Double? = null): GeoidModelCapability =
            GeoidModelCapability(
                model.info, dataSupplied = true, availability = model.availability,
                coversLocation = if (latDeg != null && lonDeg != null) model.covers(latDeg, lonDeg) else null,
            )
    }
}
