package app.surrealar.data.export

import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import app.surrealar.domain.model.validCoordinateEpochOrNull
import app.surrealar.domain.usecase.ValidateCoordinateForSaveUseCase
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.json.JSONArray
import org.json.JSONObject

/**
 * Full-fidelity "SurReal" coordinate backup format.
 *
 * Unlike the basic CSV/JSON export (id/name/lat/lon/alt/timestamp/icon/color), this preserves
 * every survey-quality and model-link field so a backup can be restored without data loss.
 * The file is schema-versioned so future readers can migrate older backups.
 *
 * Fields are added as optional keys without a [SCHEMA_VERSION] bump (readers ignore unknown keys
 * and treat absent ones as null/default), e.g. the v14 provenance keys `sourceFrame`,
 * `receiverFrame`, `coordinateEpoch`, `orthometricHeightSource`, `orthometricModel`. A [SCHEMA_VERSION] bump is
 * reserved for changes in the meaning of existing keys, so a backup with a higher version than this app knows is
 * rejected with a message ([schemaVersionOf]), never read as an older one.
 *
 * The DB v19 scalar-column drop keeps [SCHEMA_VERSION] = 1: the canonical placement keys (`modelQuat*`,
 * `modelAdjScale`, `modelAdjEus*M`) are now the authority and the only placement keys exported; the
 * superseded scalar keys (`modelScale`, `modelYawDeg`/`Pitch`/`Roll`, `modelMove*`) are no longer written
 * but are still **read on import** to reconstruct the canonical adjustment for a pre-canonical backup
 * ([jsonToCoord]). No existing key changed meaning, and dropped output keys stay compatible by contract,
 * so old backups still import and backups this app writes still import into app builds that read the
 * scalar keys.
 */
object CoordinateBackup {

    const val FORMAT_ID = "surreal-coordinate-backup"
    const val SCHEMA_VERSION = 1

    /** Export-only key naming an external capture's position reference ([app.surrealar.domain.model.PositionReferenceKind.token]). */
    const val POSITION_REFERENCE_KEY = "positionReference"

    /** Stateless; the single place that decides whether a coordinate may be persisted. */
    private val saveGate = ValidateCoordinateForSaveUseCase()

    /**
     * Upper bound on the text of a backup file. A coordinate backup is JSON text; real exports are
     * orders of magnitude smaller, and the cap keeps both the read and the parse bounded.
     */
    const val MAX_BACKUP_CHARS = 16 * 1024 * 1024

    /**
     * The single bounded entry point for user-supplied backup text with an object root.
     *
     * The import parses a file the user picks through the document picker, so this is an external
     * trust boundary. org.json parses recursively and leniently, so an unbounded parse here meant a
     * deeply nested file could exhaust the thread stack, and duplicate member names resolved
     * last-wins — two tools could read the same backup differently. [BoundedJson] is the same
     * strict, iterative, depth-bounded validator the geometry library uses for every external
     * document: strict RFC 8259, nesting at most [BoundedJson.MAX_NESTING], duplicate member names
     * rejected, every rejection an [IllegalArgumentException].
     */
    fun parseRoot(raw: String): JSONObject = BoundedJson.parseObject(raw, MAX_BACKUP_CHARS)

    /** As [parseRoot], for the legacy "basic" format whose root is a JSON array. */
    fun parseRootArray(raw: String): JSONArray = BoundedJson.parseArray(raw, MAX_BACKUP_CHARS)

    /** Returns true when [root] is a full backup (vs. the basic JSON array). */
    fun isFullBackup(root: JSONObject): Boolean = root.optString("format") == FORMAT_ID

    /**
     * Returns true when [raw] looks like a full backup (vs. the basic JSON array).
     *
     * Prefer [parseRoot] + the [JSONObject] overload when the document will also be parsed, so the
     * text is validated and parsed once instead of three times.
     */
    fun isFullBackup(raw: String): Boolean =
        runCatching { isFullBackup(parseRoot(raw)) }.getOrDefault(false)

    // ── Export ──────────────────────────────────────────────────────────────────

    /**
     * Serializes the full backup to a JSON string: every coordinate field plus the metadata for the
     * referenced [models] (not the model files themselves). [appVersion] is recorded for diagnostics.
     * The output is tagged with [FORMAT_ID]/[SCHEMA_VERSION] so [isFullBackup] and the importer can
     * recognize and version-migrate it.
     */
    fun export(coordinates: List<Coordinate>, models: List<Model>, appVersion: String?): String {
        val root = JSONObject()
        root.put("format", FORMAT_ID)
        root.put("schemaVersion", SCHEMA_VERSION)
        root.put("appVersion", appVersion ?: JSONObject.NULL)
        root.put("exportedAt", System.currentTimeMillis())

        val modelsArr = JSONArray()
        for (m in models) {
            modelsArr.put(JSONObject().apply {
                put("id", m.id)
                put("name", m.name)
                put("fileName", m.fileName)
                put("fileSize", m.fileSize)
                put("checksum", m.checksum ?: JSONObject.NULL)
                putN("defaultScale", m.defaultScale)
                putN("defaultYawDeg", m.defaultYawDeg)
                putN("originOffsetXM", m.originOffsetXM)
                putN("originOffsetYM", m.originOffsetYM)
                putN("originOffsetZM", m.originOffsetZM)
                put("units", m.units ?: JSONObject.NULL)
            })
        }
        root.put("models", modelsArr)

        val arr = JSONArray()
        for (c in coordinates) arr.put(coordToJson(c))
        root.put("coordinates", arr)

        return root.toString(2)
    }

    private fun coordToJson(c: Coordinate): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("name", c.name)
        putN("note", c.note)
        putN("latitude", c.latitude)
        putN("longitude", c.longitude)
        putN("altitude", c.altitude)
        putN("altitudeMsl", c.altitudeMsl)
        putN("geoidSeparationM", c.geoidSeparationM)
        putN("antennaHeightM", c.antennaHeightM)
        put("timestamp", c.timestamp)
        put("color", c.color)
        // provenance / quality
        put("provider", c.provider)
        putN("captureMethod", c.captureMethod)
        // Export-only, derived from captureMethod (Phase 4 stabilization WP A): "antenna" / "receiver_pole_tip" /
        // "unconfirmed" for external captures, absent otherwise. Never read back (captureMethod is the source).
        app.surrealar.domain.model.PositionReferenceKind.of(c.captureMethod,
            app.surrealar.data.local.db.ProviderTokens.isExternal(c.provider))?.let { put(POSITION_REFERENCE_KEY, it.token) }
        putN("rtkStatus", c.rtkStatus)
        putN("hdop", c.hdop)
        putN("vDop", c.vDop)
        putN("pDop", c.pDop)
        putN("horizontalAccuracyM", c.horizontalAccuracyM)
        putN("verticalAccuracyM", c.verticalAccuracyM)
        putN("satsUsed", c.satsUsed)
        putN("satsVisible", c.satsVisible)
        putN("correctionSource", c.correctionSource)
        putN("correctionAgeS", c.correctionAgeS)
        putN("correctionStationId", c.correctionStationId)
        putN("speedMps", c.speedMps)
        putN("courseDeg", c.courseDeg)
        putN("timestampSource", c.timestampSource)
        putN("multipathIndex", c.multipathIndex)
        putN("crsEpsg", c.crsEpsg)
        putN("easting", c.easting)
        putN("northing", c.northing)
        putN("utmZone", c.utmZone)
        putN("averagedSamples", c.averagedSamples)
        putN("averageDurationMs", c.averageDurationMs)
        putN("stdLatM", c.stdLatM)
        putN("stdLonM", c.stdLonM)
        putN("stdAltM", c.stdAltM)
        putN("sourceDevice", c.sourceDevice)
        putN("appVersion", c.appVersion)
        // model link + icon
        put("icon", c.icon)
        putN("iconKey", c.iconKey)
        putN("modelId", c.modelId)
        put("renderEnabled", c.renderEnabled)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
        // Model-anchoring metadata (retained columns). The operator adjustment (scale/rotation/move) is
        // the canonical placement below — the superseded scalar keys (modelScale/Yaw/Pitch/Roll/Move*)
        // are no longer written (v19). They are still read on import from older backups (see jsonToCoord).
        putN("modelVerticalOffsetM", c.modelVerticalOffsetM)
        putN("modelOriginOffsetXM", c.modelOriginOffsetXM)
        putN("modelOriginOffsetYM", c.modelOriginOffsetYM)
        putN("modelOriginOffsetZM", c.modelOriginOffsetZM)
        putN("modelPlacementOrigin", c.modelPlacementOrigin)
        // v18 canonical placement (authoritative; absent in older backups → reconstructed from the legacy
        // scalar keys on import). Preserves the exact quaternion/scale/EUS-translation across a round-trip.
        putN("modelQuatW", c.modelQuatW)
        putN("modelQuatX", c.modelQuatX)
        putN("modelQuatY", c.modelQuatY)
        putN("modelQuatZ", c.modelQuatZ)
        putN("modelAdjScale", c.modelAdjScale)
        putN("modelAdjEusXM", c.modelAdjEusXM)
        putN("modelAdjEusYM", c.modelAdjEusYM)
        putN("modelAdjEusZM", c.modelAdjEusZM)
        // v14 provenance (optional keys; absent in older backups → null = unknown)
        putN("sourceFrame", c.sourceFrame)
        putN("receiverFrame", c.receiverFrame)
        putN("coordinateEpoch", c.coordinateEpoch)
        putN("orthometricHeightSource", c.orthometricHeightSource)
        putN("orthometricModel", c.orthometricModel)
        putN("measurementSummaryJson", c.measurementSummaryJson)
    }

    // ── Import ──────────────────────────────────────────────────────────────────

    /** Outcome of parsing a backup file. Coordinates are only those that passed validation. */
    data class ImportResult(
        val schemaVersion: Int,
        val coordinates: List<Coordinate>,
        /** "name (id): reason" for entries dropped because they failed validation. */
        val skippedInvalid: List<String>,
        /** "name (id) → modelId" for imported coordinates whose model is absent from the backup. */
        val missingModelRefs: List<String>
    )

    /**
     * Parses a full backup. Each coordinate is validated; invalid ones are skipped and reported
     * (never silently dropped). A coordinate that references a model id not present in the
     * backup's model list is still imported but flagged in [ImportResult.missingModelRefs].
     */
    fun parse(raw: String): ImportResult = parse(parseRoot(raw))

    /** As [parse], for a document already validated and parsed by [parseRoot]. */
    fun parse(root: JSONObject): ImportResult {
        val schema = schemaVersionOf(root)
        // A full backup without a coordinate list is damaged, not empty (an empty backup has "coordinates": []).
        val arr = root.optJSONArray("coordinates")
            ?: throw UnsupportedBackupException("This backup file has no coordinate list (damaged or not a SurReal backup). Nothing was changed.")
        // Model defaults from the backup's model list, used to reconstruct the canonical placement for a
        // pre-canonical backup whose coordinate carries only legacy scalar overrides (jsonToCoord).
        val modelDefaults = HashMap<String, BackupModelDefaults>()
        root.optJSONArray("models")?.let { arr ->
            for (i in 0 until arr.length()) {
                val mo = arr.optJSONObject(i) ?: continue
                val id = mo.optString("id").takeIf { it.isNotBlank() } ?: continue
                modelDefaults[id] = BackupModelDefaults(
                    defaultScale = mo.optDoubleN("defaultScale"),
                    defaultYawDeg = mo.optDoubleN("defaultYawDeg"),
                    originOffsetXM = mo.optDoubleN("originOffsetXM"),
                    originOffsetYM = mo.optDoubleN("originOffsetYM"),
                    originOffsetZM = mo.optDoubleN("originOffsetZM"),
                )
            }
        }
        val backupModelIds = modelDefaults.keys.toHashSet()

        val coordinates = mutableListOf<Coordinate>()
        val skipped = mutableListOf<String>()
        val missingModels = mutableListOf<String>()

        for (i in 0 until arr.length()) {
            // A non-object entry (null, number, text) is reported like any other malformed row, never dropped silently.
            val o = arr.optJSONObject(i) ?: run {
                skipped += "entry #$i: not a coordinate object"
                null
            } ?: continue
            // One bad row (e.g. a number field holding text) is skipped and reported instead of
            // aborting the whole import. Only the exception type is kept: messages can quote values.
            val c = try {
                // A row with no altitude is skipped and reported: importing it at 0.0 m would place the
                // point ~360 m too low in PA (altitude is ellipsoidal and its column is non-null).
                if (o.optDoubleN("altitude") == null) {
                    val label = o.optString("name").ifBlank { "entry #$i" }
                    skipped += "'$label' (${o.optString("id").ifBlank { "#$i" }}): no altitude in backup"
                    continue
                }
                jsonToCoord(o, modelDefaults)
            } catch (e: Exception) {
                skipped += "entry #$i: malformed (${e.javaClass.simpleName})"
                continue
            } ?: run {
                skipped += "entry #$i: malformed"
                null
            } ?: continue

            // The same save gate as capture, manual entry and the legacy import: CoordinateValidator plus
            // the model-placement checks (positive scale, finite angles/offsets). CoordinateValidator
            // alone let a 0 or negative modelScale in, which hides the model in AR.
            val validation = saveGate(c)
            if (!validation.isValid) {
                skipped += "'${c.name}' (${c.id}): ${validation.errors.joinToString()}"
                continue
            }
            val modelId = c.modelId
            if (!modelId.isNullOrBlank() && modelId !in backupModelIds) {
                missingModels += "'${c.name}' (${c.id}) → $modelId"
            }
            coordinates += c
        }
        return ImportResult(schema, coordinates, skipped, missingModels)
    }

    /**
     * The backup's schema version, or [UnsupportedBackupException] when this app cannot read it. Absent → 1 (the
     * first backups). Unknown KEYS are forward-compatible by contract (see the class doc), so a backup written by a
     * newer app at this [SCHEMA_VERSION] still imports; a HIGHER version means the meaning of existing keys changed
     * (that is the only reason to bump it), and reading it as this version could silently misplace points, so it is
     * rejected with a message before anything is written.
     */
    internal fun schemaVersionOf(root: JSONObject): Int {
        if (!root.has("schemaVersion") || root.isNull("schemaVersion")) return 1
        val v = root.optDouble("schemaVersion", Double.NaN)
        if (!v.isFinite() || v != Math.floor(v) || v < 1) {
            throw UnsupportedBackupException("This backup has an unrecognised format version " +
                "(${root.opt("schemaVersion")}). Nothing was changed.")
        }
        if (v > SCHEMA_VERSION) {
            throw UnsupportedBackupException("This backup was made by a newer version of SurReal AR (backup format " +
                "${v.toLong()}; this app reads up to $SCHEMA_VERSION). Update the app to import it. Nothing was changed.")
        }
        return v.toInt()
    }

    /** A backup this app must not import (newer schema, damaged structure). The message is user-facing. */
    class UnsupportedBackupException(message: String) : IllegalArgumentException(message)

    /** Model defaults read from a backup's model list, for reconstructing legacy scalar placements. */
    private data class BackupModelDefaults(
        val defaultScale: Double?, val defaultYawDeg: Double?,
        val originOffsetXM: Double?, val originOffsetYM: Double?, val originOffsetZM: Double?,
    )

    private fun jsonToCoord(o: JSONObject, modelDefaults: Map<String, BackupModelDefaults>): Coordinate? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
        val name = o.optString("name", id)
        val lat = o.optDoubleN("latitude") ?: return null
        val lon = o.optDoubleN("longitude") ?: return null
        val ts = o.optLongN("timestamp") ?: System.currentTimeMillis()
        val modelId = o.optStringN("modelId")
        // Retained anchoring metadata.
        val verticalOffset = o.optDoubleN("modelVerticalOffsetM")
        val originOffsetX = o.optDoubleN("modelOriginOffsetXM")
        val originOffsetY = o.optDoubleN("modelOriginOffsetYM")
        val originOffsetZ = o.optDoubleN("modelOriginOffsetZM")
        val placementOrigin = o.optStringN("modelPlacementOrigin")
        // Canonical placement columns (authoritative). An invalid stored quaternion/scale is caught by
        // readColumns at render/validation time and surfaced, never silently reinterpreted (§9).
        var quatW = o.optDoubleN("modelQuatW"); var quatX = o.optDoubleN("modelQuatX")
        var quatY = o.optDoubleN("modelQuatY"); var quatZ = o.optDoubleN("modelQuatZ")
        var adjScale = o.optDoubleN("modelAdjScale")
        var eusX = o.optDoubleN("modelAdjEusXM"); var eusY = o.optDoubleN("modelAdjEusYM"); var eusZ = o.optDoubleN("modelAdjEusZM")
        val canonicalPresent = listOf(quatW, quatX, quatY, quatZ, adjScale, eusX, eusY, eusZ).any { it != null }
        if (!canonicalPresent) {
            // Pre-canonical backup: the superseded scalar keys are import-only (§8, backup restoration).
            // Reconstruct the canonical adjustment from an explicit override so no model placement is
            // lost; a model-linked coordinate with no override is left unset and inherits the model
            // default at render time (ResolvedPlacement.resolve), so the result is identical.
            val legacyScale = o.optDoubleN("modelScale")
            val legacyYaw = o.optDoubleN("modelYawDeg")
            val legacyPitch = o.optDoubleN("modelPitchDeg")
            val legacyRoll = o.optDoubleN("modelRollDeg")
            val legacyMoveE = o.optDoubleN("modelMoveEastM")
            val legacyMoveN = o.optDoubleN("modelMoveNorthM")
            val legacyMoveU = o.optDoubleN("modelMoveUpM")
            val hasOverride = listOf(legacyScale, legacyYaw, legacyPitch, legacyRoll, legacyMoveE, legacyMoveN, legacyMoveU).any { it != null }
            if (hasOverride && modelId != null) {
                val d = modelDefaults[modelId]
                val resolved = io.github.pennstatecs.geokit.ar.model.PlacementResolution.resolve(
                    scale = legacyScale, defaultScale = d?.defaultScale,
                    yawDeg = legacyYaw, defaultYawDeg = d?.defaultYawDeg,
                    pitchDeg = legacyPitch, rollDeg = legacyRoll,
                    verticalOffsetM = verticalOffset,
                    originOffsetXM = originOffsetX, originOffsetYM = originOffsetY, originOffsetZM = originOffsetZ,
                    defaultOriginOffsetXM = d?.originOffsetXM, defaultOriginOffsetYM = d?.originOffsetYM, defaultOriginOffsetZM = d?.originOffsetZM,
                    placementOrigin = placementOrigin,
                    moveEastM = legacyMoveE, moveNorthM = legacyMoveN, moveUpM = legacyMoveU,
                )
                runCatching { app.surrealar.ui.openinar.placement.CanonicalPlacement.fromResolved(resolved).toColumns() }
                    .getOrNull()?.let { k ->
                        quatW = k.quatW; quatX = k.quatX; quatY = k.quatY; quatZ = k.quatZ
                        adjScale = k.scale; eusX = k.eastUpSouthXM; eusY = k.eastUpSouthYM; eusZ = k.eastUpSouthZM
                    }
            }
        }
        return Coordinate(
            id = id,
            name = name,
            latitude = lat,
            longitude = lon,
            altitude = o.optDoubleN("altitude") ?: return null,   // parse() reports this case first
            timestamp = ts,
            icon = o.optString("icon", ""),
            color = o.optIntN("color") ?: 0xFF155DA8.toInt(),
            provider = o.optString("provider", "fused"),
            rtkStatus = o.optStringN("rtkStatus"),
            satsUsed = o.optIntN("satsUsed"),
            satsVisible = o.optIntN("satsVisible"),
            hdop = o.optDoubleN("hdop"),
            vDop = o.optDoubleN("vDop"),
            pDop = o.optDoubleN("pDop"),
            horizontalAccuracyM = o.optDoubleN("horizontalAccuracyM"),
            verticalAccuracyM = o.optDoubleN("verticalAccuracyM"),
            correctionSource = o.optStringN("correctionSource"),
            correctionAgeS = o.optDoubleN("correctionAgeS"),
            correctionStationId = o.optStringN("correctionStationId"),
            altitudeMsl = o.optDoubleN("altitudeMsl"),
            geoidSeparationM = o.optDoubleN("geoidSeparationM"),
            antennaHeightM = o.optDoubleN("antennaHeightM"),
            speedMps = o.optDoubleN("speedMps"),
            courseDeg = o.optDoubleN("courseDeg"),
            timestampSource = o.optStringN("timestampSource"),
            multipathIndex = o.optDoubleN("multipathIndex"),
            // An explicit null (exported from a point with no recorded CRS) stays null; only a backup
            // written before the key existed gets the historical 4326 default.
            crsEpsg = if (o.has("crsEpsg")) o.optIntN("crsEpsg") else 4326,
            easting = o.optDoubleN("easting"),
            northing = o.optDoubleN("northing"),
            utmZone = o.optStringN("utmZone"),
            note = o.optStringN("note"),
            captureMethod = o.optStringN("captureMethod"),
            averagedSamples = o.optIntN("averagedSamples"),
            averageDurationMs = o.optLongN("averageDurationMs"),
            stdLatM = o.optDoubleN("stdLatM"),
            stdLonM = o.optDoubleN("stdLonM"),
            stdAltM = o.optDoubleN("stdAltM"),
            sourceDevice = o.optStringN("sourceDevice"),
            appVersion = o.optStringN("appVersion"),
            modelId = modelId,
            iconKey = o.optStringN("iconKey"),
            renderEnabled = o.optBooleanN("renderEnabled") ?: true,
            createdAt = o.optLongN("createdAt") ?: ts,
            updatedAt = o.optLongN("updatedAt") ?: ts,
            modelVerticalOffsetM = verticalOffset,
            modelOriginOffsetXM = originOffsetX,
            modelOriginOffsetYM = originOffsetY,
            modelOriginOffsetZM = originOffsetZ,
            modelPlacementOrigin = placementOrigin,
            // v14 provenance: absent (older backup) or null → unknown. Never inferred on import.
            sourceFrame = o.optStringN("sourceFrame"),
            receiverFrame = o.optStringN("receiverFrame"),
            // Only a finite decimal year in 1980..2100 is kept; anything else (0.0, NaN, Infinity, text)
            // would shift or break ITRF2020 output later, so it is restored as unknown.
            coordinateEpoch = validCoordinateEpochOrNull(runCatching { o.optDoubleN("coordinateEpoch") }.getOrNull()),
            orthometricHeightSource = o.optStringN("orthometricHeightSource"),
            orthometricModel = o.optStringN("orthometricModel"),
            measurementSummaryJson = app.surrealar.domain.model.MeasurementSummaryCodec.validated(
                o.optStringN("measurementSummaryJson"),o.optIntN("averagedSamples")),
            // v18 canonical placement (authoritative): the stored columns, or — for a pre-canonical
            // backup carrying only legacy scalar overrides — the adjustment reconstructed from them above.
            modelQuatW = quatW,
            modelQuatX = quatX,
            modelQuatY = quatY,
            modelQuatZ = quatZ,
            modelAdjScale = adjScale,
            modelAdjEusXM = eusX,
            modelAdjEusYM = eusY,
            modelAdjEusZM = eusZ,
        )
    }
}

// ── JSON null-preserving helpers ────────────────────────────────────────────────

/** Null, NaN and ±Infinity are written as JSON null (org.json throws on non-finite numbers). */
private fun JSONObject.putN(key: String, value: Any?) {
    val safe = when (value) {
        null -> JSONObject.NULL
        is Double -> if (value.isFinite()) value else JSONObject.NULL
        is Float -> if (value.isFinite()) value else JSONObject.NULL
        else -> value
    }
    put(key, safe)
}

private fun JSONObject.has2(key: String): Boolean = has(key) && !isNull(key)
private fun JSONObject.optDoubleN(key: String): Double? = if (has2(key)) getDouble(key) else null
private fun JSONObject.optIntN(key: String): Int? = if (has2(key)) getInt(key) else null
private fun JSONObject.optLongN(key: String): Long? = if (has2(key)) getLong(key) else null
private fun JSONObject.optStringN(key: String): String? = if (has2(key)) getString(key) else null
private fun JSONObject.optBooleanN(key: String): Boolean? = if (has2(key)) getBoolean(key) else null
