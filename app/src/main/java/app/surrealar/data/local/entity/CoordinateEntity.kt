package app.surrealar.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import app.surrealar.domain.model.CorrectionSource
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus

/**
 * Each row represents ONE captured point (when user taps +).
 * altitude = ellipsoidal height (from RS2+/fused). Use altitudeMsl if you compute MSL.
 */
@Entity(
    tableName = "coordinates",
    indices = [
        Index("timestamp"),                      // common query
        Index("provider"),                       // quick filter by source
        Index(value = ["latitude","longitude"]), // lightweight spatial filter
        Index("rtkStatus"),                      // filter by fix quality
        Index("icon"),                           // count/filter by model icon
        Index("horizontalAccuracyM")             // accuracy threshold queries
    ]
)
data class CoordinateEntity(
    @PrimaryKey val id: String,            // Unique ID (e.g., UUID)
    val name: String,                      // Friendly label
    val latitude: Double,                  // latitude in stored geographic CRS
    val longitude: Double,                 // longitude in stored geographic CRS

    // IMPORTANT: Ellipsoidal height (as output by RS2+/NMEA GGA). Keep existing field.
    val altitude: Double,                  // ellipsoidal meters

    val timestamp: Long,                   // epoch millis
    val icon: String,                      // UI icon name
    val color: Int,                        // ARGB marker color — auto-assigned default; no longer user-selectable

    // --- Provenance & quality (now type-safe enums) ---
    val provider: Provider = Provider.INTERNAL,     // INTERNAL | EXTERNAL_TCP | EXTERNAL_BT | REPLAY | MODEL | OTHER
    val rtkStatus: RtkStatus? = null,               // FIX | FLOAT | DGPS | SINGLE | INVALID
    val satsUsed: Int? = null,
    val satsVisible: Int? = null,                   // Total satellites in view
    val hdop: Double? = null,
    val vDop: Double? = null,                       // Vertical dilution of precision
    val pDop: Double? = null,                       // Position dilution of precision
    val horizontalAccuracyM: Double? = null,
    val verticalAccuracyM: Double? = null,
    val correctionSource: CorrectionSource? = null, // NTRIP | LORA | BASE_TCP | UNKNOWN
    val correctionAgeS: Double? = null,             // seconds
    val correctionStationId: String? = null,        // Correction station ID
    val speedMps: Double? = null,                   // Speed over ground (m/s)
    val courseDeg: Double? = null,                  // Course over ground (degrees)
    val timestampSource: String? = null,            // Source of timestamp
    val multipathIndex: Double? = null,             // Multipath index

    // --- Heights / CRS ---
    val altitudeMsl: Double? = null,       // orthometric (if computed)
    val geoidSeparationM: Double? = null,  // ellipsoidal - MSL
    val antennaHeightM: Double? = null,    // v11: pole/antenna offset applied at capture (provenance)
    val crsEpsg: Int? = 4326,              // geographic CRS of stored position; null = unknown

    // Optional projected snapshot (if you display/export it)
    val easting: Double? = null,
    val northing: Double? = null,
    val utmZone: String? = null,           // e.g., "17T"

    // --- Survey/Audit ---
    val note: String? = null,
    val captureMethod: String? = null,    // auto-set: internal_gps | external_gnss | model_embedded | map_tap | manual | imported | averaged
    val averagedSamples: Int? = null,
    val averageDurationMs: Long? = null,
    val stdLatM: Double? = null,           // from GST if present
    val stdLonM: Double? = null,
    val stdAltM: Double? = null,

    // --- Device/App provenance (optional) ---
    val sourceDevice: String? = null,      // e.g., RS2+ serial/model
    val appVersion: String? = null,        // for export/audit

    // ─── v10: explicit model association (replaces the icon = "model:<id>" convention) ───
    // modelId holds the linked model's id; iconKey holds a built-in/simple icon name.
    // They are mutually exclusive in practice. Legacy rows keep their icon value AND are
    // backfilled into these columns by MIGRATION_9_10; consumers migrate to these in later stages.
    val modelId: String? = null,
    val iconKey: String? = null,
    @ColumnInfo(defaultValue = "1") val renderEnabled: Boolean = true,
    @ColumnInfo(defaultValue = "0") val createdAt: Long = 0L,
    @ColumnInfo(defaultValue = "0") val updatedAt: Long = 0L,

    // ─── v10: per-coordinate model placement overrides (nullable; renderer falls back to
    // the model's defaults, then hard defaults). Unset for coordinates without a model. ───
    val modelScale: Double? = null,
    val modelYawDeg: Double? = null,
    val modelPitchDeg: Double? = null,
    val modelRollDeg: Double? = null,
    val modelVerticalOffsetM: Double? = null,
    val modelOriginOffsetXM: Double? = null,
    val modelOriginOffsetYM: Double? = null,
    val modelOriginOffsetZM: Double? = null,

    // ─── v12: which model-local point aligns to the anchor (ORIGIN/CENTER/BOTTOM_CENTER/CUSTOM).
    // Null → the renderer's historical CENTER behavior, so existing coordinates do not shift. ───
    val modelPlacementOrigin: String? = null,

    // ─── v13: AR "move model" offset (metres east / north / up of the surveyed point, nullable).
    // A world-frame shift of the rendered model only; latitude/longitude/altitude never change. ───
    val modelMoveEastM: Double? = null,
    val modelMoveNorthM: Double? = null,
    val modelMoveUpM: Double? = null,

    // ─── v14: coordinate provenance (all nullable; NULL = unknown/legacy, never back-filled).
    // Tokens: app.surrealar.domain.model.FrameTokens / OrthometricHeightSource / OrthometricModel. ───
    val sourceFrame: String? = null,             // frame of latitude/longitude/altitude (geokit ReferenceFrame id)
    val receiverFrame: String? = null,           // frame the receiver delivered before feed normalisation
    val coordinateEpoch: Double? = null,         // decimal year of the coordinates (≠ timestamp, ≠ frame ref. epoch)
    val orthometricHeightSource: String? = null, // provenance of altitudeMsl/geoidSeparationM
    val orthometricModel: String? = null,        // geoid model of altitudeMsl when known
    val measurementSummaryJson: String? = null,

    // ─── v18: canonical model placement (Phase 2, Milestone B) — the durable source of truth.
    // The operator's physical adjustment as a GeoKit similarity in the anchor East-Up-South (EUS)
    // working frame: a unit quaternion (modelQuat*), a uniform physical scale (modelAdjScale, formerly
    // folded into renderer normalisation) and an EUS translation in metres (modelAdjEus*M: x = east,
    // y = up, z = −north). All nullable: NULL = not yet written → the resolver derives the placement
    // from the legacy scalar columns above. The scalar columns are retained this version as that
    // fallback; the origin metadata (modelPlacementOrigin, modelOriginOffset*, modelVerticalOffsetM) is
    // retained permanently as derived-base metadata. See app.surrealar.ui.openinar.placement.CanonicalPlacement. ───
    val modelQuatW: Double? = null,
    val modelQuatX: Double? = null,
    val modelQuatY: Double? = null,
    val modelQuatZ: Double? = null,
    val modelAdjScale: Double? = null,
    val modelAdjEusXM: Double? = null,
    val modelAdjEusYM: Double? = null,
    val modelAdjEusZM: Double? = null,
)
