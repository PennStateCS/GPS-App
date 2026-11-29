package io.github.pennstatecs.geokit.crs

import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.datum.weakestStatus
import io.github.pennstatecs.geokit.status.ProductStatus

/** Whether a catalog can be used. */
public enum class CrsCatalogStatus {
    /** At least one operational definition. */
    SUPPORTED,

    /** No operational definition (see [CrsCatalog.explanation]). */
    UNSUPPORTED,
}

/**
 * One catalog of a [CrsRegistry].
 * @property id the catalog. @property dataset provenance of the catalog's definitions.
 * @property entries every definition, operational or not, in catalog order.
 * @property problems lines a catalog file could not load (empty for built-in catalogs).
 * @property explanation why the catalog is [CrsCatalogStatus.UNSUPPORTED], null when supported.
 */
public class CrsCatalog internal constructor(
    public val id: CrsCatalogId,
    public val dataset: String,
    public val entries: List<CrsDefinition>,
    public val problems: List<String>,
    unsupportedExplanation: String,
) {
    /** The operational definitions only. */
    public val operational: List<CrsDefinition> = entries.filter { it.operational }

    /** [CrsCatalogStatus.SUPPORTED] if the catalog has operational definitions. */
    public val status: CrsCatalogStatus =
        if (operational.isEmpty()) CrsCatalogStatus.UNSUPPORTED else CrsCatalogStatus.SUPPORTED

    public val explanation: String? = if (status == CrsCatalogStatus.UNSUPPORTED) unsupportedExplanation else null

    /** Number of definitions the catalog knows (operational or not). */
    public val definedCount: Int get() = entries.size

    /** Number of operational (verified, usable) definitions. */
    public val operationalCount: Int get() = operational.size

    /**
     * Product status of the catalog: the weakest status among its operational definitions (a catalog with
     * any beta zone is beta), [ProductStatus.UNAVAILABLE] when none is operational.
     */
    public val productStatus: ProductStatus =
        if (operational.isEmpty()) ProductStatus.UNAVAILABLE else weakestStatus(operational.map { it.status })

    /** True when using the operational definitions needs explicit beta opt-in ([ProductStatus.VERIFIED_BETA]). */
    public val requiresBetaOptIn: Boolean get() = productStatus == ProductStatus.VERIFIED_BETA

    /** Distinct frames of the operational definitions, in [ReferenceFrame] order. */
    public val operationalFrames: List<ReferenceFrame> by lazy {
        operational.mapNotNull { it.frame }.distinct().sortedBy { it.ordinal }
    }

    override fun toString(): String = "CrsCatalog(${id.id}, ${operational.size}/${entries.size} operational, $status)"
}
