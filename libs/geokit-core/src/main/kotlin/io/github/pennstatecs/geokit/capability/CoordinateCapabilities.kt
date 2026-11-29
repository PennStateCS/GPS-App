package io.github.pennstatecs.geokit.capability

import io.github.pennstatecs.geokit.crs.CrsCatalog
import io.github.pennstatecs.geokit.crs.CrsDefinition
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameReachability
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelCapability
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.status.ProductStatus

/**
 * One CRS catalog in a [CoordinateCapabilityReport]: the [catalog] itself (defined vs operational counts,
 * [CrsCatalog.productStatus], [CrsCatalog.requiresBetaOptIn], dataset, explanation) and, when the report was
 * made for a location, the operational definitions there ([atLocation], beta ones included; null without a
 * location).
 */
public data class CrsCatalogCapability(val catalog: CrsCatalog, val atLocation: List<CrsDefinition>?) {
    /** Product status of the catalog. */
    public val status: ProductStatus get() = catalog.productStatus
}

/**
 * What a configuration of GeoKit registries and caller-supplied geoid models can do. Built only from the
 * registries' and models' own metadata ([CoordinateCapabilities.discover]).
 *
 * @property sourceFrame the frame [frames] are reached from. @property epoch the coordinate epoch of the lookups.
 * @property frames reachability of each requested frame from [sourceFrame] (path, status, beta opt-in, reason).
 * @property crsCatalogs every catalog of the CRS registry.
 * @property geoidModels the supplied models (data supplied) followed by the known-only ones (metadata only).
 * @property latDeg / [lonDeg] the location of the location-specific fields, or null.
 */
public data class CoordinateCapabilityReport(
    val sourceFrame: ReferenceFrame,
    val epoch: CoordinateEpoch,
    val frames: List<FrameReachability>,
    val crsCatalogs: List<CrsCatalogCapability>,
    val geoidModels: List<GeoidModelCapability>,
    val latDeg: Double?,
    val lonDeg: Double?,
) {
    /** True when anything usable in this configuration needs explicit beta opt-in. */
    public val hasBetaProducts: Boolean
        get() = frames.any { it.requiresBetaOptIn } || crsCatalogs.any { it.catalog.requiresBetaOptIn } ||
            geoidModels.any { it.requiresBetaOptIn && it.usable }
}

/** Capability discovery over existing registries and supplied models (no registry of its own). */
public object CoordinateCapabilities {

    /**
     * Reports what [crs] (and its frame registry, unless [frames] is given), and the supplied [geoidModels]
     * can do. [knownGeoids] lists models known only by metadata (reported with `dataSupplied = false`).
     * With [latDeg] and [lonDeg] the report adds the operational CRS definitions at that point and whether
     * each supplied model covers it. No geoid data is loaded (the CRS catalogs are parsed on first use, as by
     * [CrsRegistry.catalogs]: call off the main thread).
     *
     * @param targets the frames to report reachability for (default: every [ReferenceFrame]).
     */
    public fun discover(
        crs: CrsRegistry = CrsRegistry.DEFAULT,
        frames: FrameTransformationRegistry = crs.frameRegistry,
        geoidModels: List<GeoidModel> = emptyList(),
        knownGeoids: List<GeoidModelInfo> = emptyList(),
        sourceFrame: ReferenceFrame = ReferenceFrame.WGS84_AS_ITRF2014,
        epoch: CoordinateEpoch = CoordinateEpoch(DEFAULT_EPOCH),
        targets: List<ReferenceFrame> = ReferenceFrame.entries,
        latDeg: Double? = null,
        lonDeg: Double? = null,
    ): CoordinateCapabilityReport {
        val located = latDeg != null && lonDeg != null
        return CoordinateCapabilityReport(
            sourceFrame = sourceFrame,
            epoch = epoch,
            frames = frames.reachability(sourceFrame, targets, epoch),
            crsCatalogs = crs.catalogs.map { c ->
                CrsCatalogCapability(c, if (located) crs.atPosition(latDeg!!, lonDeg!!, c.id, includeBeta = true) else null)
            },
            geoidModels = geoidModels.map { GeoidModelCapability.of(it, latDeg.takeIf { located }, lonDeg.takeIf { located }) } +
                knownGeoids.map { GeoidModelCapability.known(it) },
            latDeg = latDeg.takeIf { located },
            lonDeg = lonDeg.takeIf { located },
        )
    }

    /** Default lookup epoch: 2020.0 (the 2022 frames' reference epoch). Reachability does not depend on it. */
    public const val DEFAULT_EPOCH: Double = 2020.0
}
