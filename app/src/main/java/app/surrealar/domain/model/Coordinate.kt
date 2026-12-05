package app.surrealar.domain.model

/**
 * Domain model for a captured coordinate point — the app's primary survey record.
 *
 * Position semantics:
 * - latitude/longitude in EPSG:4326 (degrees)
 * - altitude = ellipsoidal height (meters)
 * - altitudeMsl (meters) and geoidSeparationM (meters) are optional extras from GGA
 *
 * **Survey data vs. visual data.** Most fields are *survey data* (the measured position and its
 * quality: lat/lon/alt, [rtkStatus], accuracies, DOPs, corrections, UTM, std-devs) and must be
 * preserved exactly. The model-link and placement fields are *visual data*:
 * - [modelId] links a 3D model (the explicit column; supersedes the legacy `icon = "model:<id>"`
 *   convention, which is still read via [CoordinateModelLink]).
 * - [iconKey] is the built-in/simple icon used when no model is linked.
 * - The canonical placement columns (`modelQuat*`, `modelAdjScale`, `modelAdjEus*M`) hold the
 *   operator's physical adjustment of a linked model, and [modelVerticalOffsetM] / the
 *   `modelOriginOffset*` fields are model-anchoring metadata; both are AR *visual* data that change how
 *   a linked model is drawn, never the coordinate's measured position.
 *
 * Persisted via [app.surrealar.data.repository.mapper] — keep that mapping in sync.
 */
data class Coordinate(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    /**
     * Ellipsoidal height in metres (required, non-null). Capture paths must supply a real value;
     * unknown altitude is never stored as `0.0` (a fake sea-level reading). GNSS capture blocks until
     * altitude is available, and the validator rejects non-finite values — see
     * [app.surrealar.domain.coordinates.CoordinateValidator].
     */
    val altitude: Double,
    val timestamp: Long,
    val icon: String,
    // Marker color (ARGB). No longer user-selectable — auto-assigned a default (app primary).
    // Retained because map/list/AR marker rendering still reads it; existing rows keep their value.
    val color: Int,
    val provider: String = "fused",
    val rtkStatus: String? = null,
    val satsUsed: Int? = null,
    val satsVisible: Int? = null,                   // Total satellites in view
    val hdop: Double? = null,
    val vDop: Double? = null,                       // Vertical dilution of precision
    val pDop: Double? = null,                       // Position dilution of precision
    val horizontalAccuracyM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val correctionSource: String? = null,
    val correctionAgeS: Double? = null,
    val correctionStationId: String? = null,        // Correction station ID
    val altitudeMsl: Double? = null,
    val geoidSeparationM: Double? = null,
    /**
     * Antenna/pole vertical offset (metres) that was applied at capture: [altitude] and
     * [altitudeMsl] are the ground mark (antenna altitude − this offset). Recorded for provenance so
     * the original measurement can be re-derived. Null when no offset was applied (e.g. phone GPS).
     */
    val antennaHeightM: Double? = null,
    val speedMps: Double? = null,                   // Speed over ground (m/s)
    val courseDeg: Double? = null,                  // Course over ground (degrees)
    val timestampSource: String? = null,            // Source of timestamp
    val multipathIndex: Double? = null,             // Multipath index
    val crsEpsg: Int? = 4326,
    val easting: Double? = null,
    val northing: Double? = null,
    val utmZone: String? = null,
    val note: String? = null,
    // How the position was acquired (auto-set): internal_gps | external_gnss | model_embedded | map_tap | manual | imported | averaged
    val captureMethod: String? = null,
    val averagedSamples: Int? = null,
    val averageDurationMs: Long? = null,
    val stdLatM: Double? = null,
    val stdLonM: Double? = null,
    val stdAltM: Double? = null,
    val sourceDevice: String? = null,
    val appVersion: String? = null,

    // v10: explicit model association (replaces icon = "model:<id>"). See CoordinateEntity.
    val modelId: String? = null,
    val iconKey: String? = null,
    val renderEnabled: Boolean = true,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,

    // Model-anchoring metadata (null = use model default). Retained permanently; not part of the
    // canonical adjustment. The operator adjustment (scale/rotation/move) that these used to accompany
    // was the seven scalar columns, dropped in v19 — it lives only in the canonical columns below.
    val modelVerticalOffsetM: Double? = null,
    val modelOriginOffsetXM: Double? = null,
    val modelOriginOffsetYM: Double? = null,
    val modelOriginOffsetZM: Double? = null,

    // v12: model-local placement origin preset (ORIGIN/CENTER/BOTTOM_CENTER/CUSTOM); null = CENTER.
    val modelPlacementOrigin: String? = null,

    // v14: coordinate provenance. Null = unknown (legacy rows, manual/imported/model points); readers
    // resolve unknown to today's behaviour. Tokens in CoordinateProvenance.kt.
    /** Frame of [latitude]/[longitude]/[altitude]: a geokit `ReferenceFrame` id ([FrameTokens]). */
    val sourceFrame: String? = null,
    /**
     * Frame the receiver/network delivered before the feed normalised it ([FrameTokens.ITRF2014] /
     * [FrameTokens.NAD83_2011]). Provenance only: taken from the settings snapshot at capture start (the
     * External receiver datum setting), so a datum change during an averaging capture records the old
     * frame. The stored numbers are unaffected (the feed normalised every fix as it arrived).
     */
    val receiverFrame: String? = null,
    /**
     * Decimal year the coordinates refer to; distinct from [timestamp] and from a frame's reference epoch.
     * Only finite values in 1980..2100 are meaningful ([validCoordinateEpochOrNull]); others read as unknown.
     */
    val coordinateEpoch: Double? = null,
    /** Provenance of [altitudeMsl]/[geoidSeparationM] ([OrthometricHeightSource]). */
    val orthometricHeightSource: String? = null,
    /** Geoid model of [altitudeMsl] when known ([OrthometricModel]); null = unknown. */
    val orthometricModel: String? = null,
    val measurementSummaryJson: String? = null,

    // v18: canonical model placement (Phase 2, Milestone B) — the durable SOLE source of truth for the
    // operator's physical adjustment (v19 dropped the superseded scalar fields). A GeoKit similarity in
    // the anchor East-Up-South working frame: unit quaternion (modelQuat*), uniform physical scale
    // (modelAdjScale) and EUS translation metres (modelAdjEus*M: x=east, y=up, z=−north). All eight null
    // = no placement written → the resolver inherits the model default; a partial set is a torn record,
    // surfaced not reinterpreted. See app.surrealar.ui.openinar.placement.CanonicalPlacement.
    val modelQuatW: Double? = null,
    val modelQuatX: Double? = null,
    val modelQuatY: Double? = null,
    val modelQuatZ: Double? = null,
    val modelAdjScale: Double? = null,
    val modelAdjEusXM: Double? = null,
    val modelAdjEusYM: Double? = null,
    val modelAdjEusZM: Double? = null,
)
