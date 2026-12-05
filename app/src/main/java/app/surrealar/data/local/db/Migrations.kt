package app.surrealar.data.local.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.PlacementResolution

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS index_coordinates_rtkStatus ON coordinates(rtkStatus)")
    }
}

/**
 * Migration 3 -> 4: no-op.
 *
 * The exported schemas (schemas/.../3.json and 4.json) are byte-identical for both the
 * coordinates and models tables — version 4 was a database version bump with no schema
 * change. This bridge exists only so Room has a continuous migration path from 3 to 4 and
 * never falls back to a destructive migration (which would delete saved coordinates/models).
 * Room's post-migration identity-hash check passes because the table structure is unchanged.
 */
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Intentionally empty: schema 3 and schema 4 are identical.
    }
}

/**
 * Migration 4 -> 5: add thumbnailFileName and thumbnailFilePath columns to the models table.
 *
 * Kept as a named class (rather than an `object : Migration` like the others) for historical
 * reasons — [AppDatabase] and the migration tests reference it as `Migration4To5()`.
 */
class Migration4To5 : Migration(4, 5) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE models ADD COLUMN thumbnailFileName TEXT")
        db.execSQL("ALTER TABLE models ADD COLUMN thumbnailFilePath TEXT")
    }
}

/**
 * Migration 5 -> 6: add auto-populated capture-method provenance to coordinates.
 * Nullable, so existing rows migrate cleanly with NULL values.
 */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN captureMethod TEXT")
    }
}

/**
 * Migration 8 -> 9: add indices on rtkStatus, icon, and horizontalAccuracyM to speed up
 * the common filter queries.  Uses IF NOT EXISTS so re-running is safe (e.g. rtkStatus was
 * already added by MIGRATION_2_3).
 */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE INDEX IF NOT EXISTS index_coordinates_rtkStatus ON coordinates(rtkStatus)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_coordinates_icon ON coordinates(icon)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_coordinates_horizontalAccuracyM ON coordinates(horizontalAccuracyM)")
    }
}

/**
 * Migration 9 -> 10: additive only. No existing column is dropped or retyped, so all user
 * data is preserved.
 *
 * coordinates gains:
 *  - modelId / iconKey            explicit model association, replacing the icon = "model:<id>"
 *                                 string convention (the legacy icon column is kept untouched).
 *  - renderEnabled                whether a linked model should render (default 1/true).
 *  - createdAt / updatedAt        audit timestamps, backfilled from the existing timestamp.
 *  - model{Scale,Yaw,Pitch,Roll}Deg, modelVerticalOffsetM, modelOriginOffset{X,Y,Z}M
 *                                 per-coordinate placement overrides (nullable = use defaults).
 *
 * models gains:
 *  - checksum, isValid, validationErrorsJson       model-health fields (default isValid = 1).
 *  - defaultScale, defaultYawDeg, originOffset{X,Y,Z}M, boundingBoxJson, units
 *                                 default placement metadata (safe numeric defaults).
 *
 * Backfill: legacy icon values are split into modelId (when icon starts with "model:") or
 * iconKey (otherwise); createdAt/updatedAt are seeded from timestamp. The defaultValue clauses
 * here must match the @ColumnInfo(defaultValue = ...) annotations on the entities so Room's
 * post-migration schema validation passes.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // --- coordinates: model association ---
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelId TEXT")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN iconKey TEXT")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN renderEnabled INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN createdAt INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")

        // --- coordinates: per-coordinate placement overrides (nullable) ---
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelScale REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelYawDeg REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelPitchDeg REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelRollDeg REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelVerticalOffsetM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelOriginOffsetXM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelOriginOffsetYM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelOriginOffsetZM REAL")

        // --- coordinates: backfill association + audit timestamps from existing data ---
        db.execSQL("UPDATE coordinates SET modelId = substr(icon, 7) WHERE icon LIKE 'model:%'")
        db.execSQL("UPDATE coordinates SET iconKey = icon WHERE icon NOT LIKE 'model:%'")
        db.execSQL("UPDATE coordinates SET createdAt = timestamp, updatedAt = timestamp")

        // --- models: health / validation ---
        db.execSQL("ALTER TABLE models ADD COLUMN checksum TEXT")
        db.execSQL("ALTER TABLE models ADD COLUMN isValid INTEGER NOT NULL DEFAULT 1")
        db.execSQL("ALTER TABLE models ADD COLUMN validationErrorsJson TEXT")

        // --- models: default placement metadata ---
        db.execSQL("ALTER TABLE models ADD COLUMN defaultScale REAL NOT NULL DEFAULT 1.0")
        db.execSQL("ALTER TABLE models ADD COLUMN defaultYawDeg REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE models ADD COLUMN originOffsetXM REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE models ADD COLUMN originOffsetYM REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE models ADD COLUMN originOffsetZM REAL NOT NULL DEFAULT 0.0")
        db.execSQL("ALTER TABLE models ADD COLUMN boundingBoxJson TEXT")
        db.execSQL("ALTER TABLE models ADD COLUMN units TEXT")
    }
}

/**
 * Migration 10 -> 11: coordinates gain `antennaHeightM` — the pole/antenna vertical offset (metres)
 * that was applied to the stored altitude at capture time. Nullable; existing rows had no offset
 * applied, so leaving it NULL is correct (their altitude is already the measured value).
 */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN antennaHeightM REAL")
    }
}

/**
 * Migration 11 -> 12: coordinates gain `modelPlacementOrigin` — which model-local point aligns to the
 * AR anchor (ORIGIN/CENTER/BOTTOM_CENTER/CUSTOM). Nullable; NULL means the renderer's historical
 * CENTER behavior, so existing coordinates render exactly as before.
 */
val MIGRATION_11_12 = object : Migration(11, 12) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelPlacementOrigin TEXT")
    }
}

/**
 * Migration 12 -> 13: coordinates gain the AR "move model" offset — metres east / north / up of the
 * surveyed point that the rendered model is shifted by. Nullable; NULL = not moved, so existing
 * coordinates render exactly as before. Latitude/longitude/altitude are untouched.
 */
val MIGRATION_12_13 = object : Migration(12, 13) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelMoveEastM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelMoveNorthM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelMoveUpM REAL")
    }
}

/**
 * Migration 13 -> 14: coordinates gain provenance metadata — `sourceFrame` (frame of the stored
 * lat/lon/h), `receiverFrame` (frame the receiver delivered before feed normalisation),
 * `coordinateEpoch` (decimal year), `orthometricHeightSource` and `orthometricModel` (provenance of
 * altitudeMsl). ADD COLUMN only, all nullable, no UPDATE: existing rows read NULL = unknown/legacy
 * and keep every stored value unchanged.
 */
val MIGRATION_13_14 = object : Migration(13, 14) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN sourceFrame TEXT")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN receiverFrame TEXT")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN coordinateEpoch REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN orthometricHeightSource TEXT")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN orthometricModel TEXT")
    }
}

/**
 * Migration 6 -> 7: no-op.
 *
 * The exported schemas (schemas/.../6.json and 7.json) are byte-identical for both the
 * coordinates and models tables — version 7 was a database version bump with no schema
 * change. (For the record, there were never `pointCode`/`pointType` columns in any exported
 * schema, despite older claims to the contrary.) This bridge keeps the migration path from 6
 * to 7 continuous so Room never resorts to a destructive migration.
 */
val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // Intentionally empty: schema 6 and schema 7 are identical.
    }
}

/**
 * Migration 7 -> 8: persist the embedded geographic origin extracted from georeferenced
 * GLBs (reprojection erases the in-file signal, so we store it on the model). All nullable.
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE models ADD COLUMN embeddedLatitude REAL")
        db.execSQL("ALTER TABLE models ADD COLUMN embeddedLongitude REAL")
        db.execSQL("ALTER TABLE models ADD COLUMN embeddedAltitudeM REAL")
    }
}

/** Additive provenance migration; existing records keep unknown measurement origins. */
val MIGRATION_14_15 = object : Migration(14, 15) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN measurementSummaryJson TEXT")
    }
}

/** Placement save receipts are independent of coordinate imports and replacements. */
val MIGRATION_15_16 = object : Migration(15, 16) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS placement_save_receipts (operationId TEXT NOT NULL, coordinateId TEXT NOT NULL, committedRevision INTEGER NOT NULL, PRIMARY KEY(operationId))")
    }
}

/** Registration generations do not modify existing survey data or receipt evidence. */
val MIGRATION_16_17 = object : Migration(16, 17) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS registration_generation (id INTEGER NOT NULL, token TEXT NOT NULL, PRIMARY KEY(id))")
        db.execSQL("ALTER TABLE placement_save_receipts ADD COLUMN databaseGeneration TEXT")
    }
}

/**
 * v18 — the canonical, durable model placement (Phase 2, Milestone B).
 *
 * Adds the eight nullable columns of the [CanonicalPlacement] representation — a unit quaternion
 * (`modelQuatW/X/Y/Z`), a uniform physical scale (`modelAdjScale`) and a translation in the anchor
 * East-Up-South working frame (`modelAdjEusXM/YM/ZM`) — and **freezes** every existing model-linked
 * placement into it, so the quaternion representation becomes the persisted source of truth without
 * changing any model's physical position.
 *
 * The scalar placement columns (`modelScale`, `modelYawDeg/PitchDeg/RollDeg`, `modelMove*`) are left in
 * place for this version: they remain readable so the app can fall back to deriving the canonical
 * placement for any row this migration did not populate (and a later version drops them once nothing
 * reads them). The origin metadata (`modelPlacementOrigin`, `modelOriginOffset*`, `modelVerticalOffsetM`)
 * is retained permanently — it is model/anchor authoring metadata that reconstructs the derived base.
 *
 * Population is the exact production resolution ([PlacementResolution.resolve], per-coordinate override →
 * model default) followed by [CanonicalPlacement.fromResolved], so the frozen quaternion maps model
 * points to the identical physical coordinates (pinned by the migration tests, which compare transformed
 * points). Only rows whose `modelId` resolves to an existing model are populated — a coordinate with no
 * (or a dangling) model renders nothing, so its placement is left unset. Each row is converted
 * defensively: a row that cannot be converted is left unset rather than aborting the whole upgrade, and
 * the read path still derives its placement from the retained scalars. No survey data (latitude,
 * longitude, altitude or any quality field) is read or written.
 */
val MIGRATION_17_18 = object : Migration(17, 18) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelQuatW REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelQuatX REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelQuatY REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelQuatZ REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelAdjScale REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelAdjEusXM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelAdjEusYM REAL")
        db.execSQL("ALTER TABLE coordinates ADD COLUMN modelAdjEusZM REAL")

        // Collect first, then update, so the table is not modified while its SELECT cursor is open.
        val updates = ArrayList<Pair<String, CanonicalPlacement.Columns>>()
        db.query(
            "SELECT c.id, c.modelScale, c.modelYawDeg, c.modelPitchDeg, c.modelRollDeg, c.modelVerticalOffsetM, " +
                "c.modelOriginOffsetXM, c.modelOriginOffsetYM, c.modelOriginOffsetZM, c.modelPlacementOrigin, " +
                "c.modelMoveEastM, c.modelMoveNorthM, c.modelMoveUpM, " +
                "m.defaultScale, m.defaultYawDeg, m.originOffsetXM, m.originOffsetYM, m.originOffsetZM " +
                "FROM coordinates c JOIN models m ON c.modelId = m.id",
        ).use { cursor ->
            fun dN(i: Int): Double? = if (cursor.isNull(i)) null else cursor.getDouble(i)
            fun sN(i: Int): String? = if (cursor.isNull(i)) null else cursor.getString(i)
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                runCatching {
                    val placement = PlacementResolution.resolve(
                        scale = dN(1), defaultScale = dN(13),
                        yawDeg = dN(2), defaultYawDeg = dN(14),
                        pitchDeg = dN(3), rollDeg = dN(4),
                        verticalOffsetM = dN(5),
                        originOffsetXM = dN(6), originOffsetYM = dN(7), originOffsetZM = dN(8),
                        defaultOriginOffsetXM = dN(15), defaultOriginOffsetYM = dN(16), defaultOriginOffsetZM = dN(17),
                        placementOrigin = sN(9),
                        moveEastM = dN(10), moveNorthM = dN(11), moveUpM = dN(12),
                    )
                    CanonicalPlacement.fromResolved(placement).toColumns()
                }.getOrNull()?.let { updates += id to it }
            }
        }
        for ((id, c) in updates) {
            db.execSQL(
                "UPDATE coordinates SET modelQuatW=?, modelQuatX=?, modelQuatY=?, modelQuatZ=?, " +
                    "modelAdjScale=?, modelAdjEusXM=?, modelAdjEusYM=?, modelAdjEusZM=? WHERE id=?",
                arrayOf<Any>(
                    c.quatW, c.quatX, c.quatY, c.quatZ, c.scale, c.eastUpSouthXM, c.eastUpSouthYM, c.eastUpSouthZM, id,
                ),
            )
        }
    }
}

/**
 * v19 — drop the superseded scalar model-placement columns (Phase 2, Milestone B5).
 *
 * The canonical placement columns ([CanonicalPlacement]) have been the live read/write authority since
 * v18 (frozen there, and every write path writes them). The seven scalar columns `modelScale`,
 * `modelYawDeg`/`modelPitchDeg`/`modelRollDeg` and `modelMoveEastM`/`modelMoveNorthM`/`modelMoveUpM` are
 * now redundant and removed. The origin metadata (`modelPlacementOrigin`, `modelOriginOffset*M`,
 * `modelVerticalOffsetM`) is retained permanently — it is anchoring metadata, not the adjustment.
 *
 * **Freeze first (no placement lost):** any model-linked row that still has *no* canonical columns (all
 * eight NULL) but does have scalar placement is converted — exactly as [MIGRATION_17_18] does
 * ([PlacementResolution.resolve] → [CanonicalPlacement.fromResolved]) — before the columns are dropped.
 * After v18 every such row is already frozen, so this is defensive; it reads scalar + model-default
 * values only and writes the canonical columns only.
 *
 * **Fail-safe before the destructive drop (§6):** a pre-drop guard then verifies that every row the freeze
 * step *attempted* — a model-linked row whose model still exists, so the JOIN reached it — was actually
 * frozen. A row that was reached but produced no canonical columns means its conversion failed; dropping
 * the scalar columns would then erase a placement that could have been preserved, so the migration throws,
 * Room rolls the transaction back, and the original v18 database (schema and data) is left intact. No
 * default is ever substituted (that would reinterpret, not preserve). `PlacementResolution.resolve` →
 * `CanonicalPlacement.of` is total, so by construction this never fires today; it is the structural net
 * against a future non-total conversion. Rows whose `modelId` no longer resolves to a model are not guarded
 * here: the freeze JOIN never reached them, and the established contract (v17→v18, and the v19 schema the
 * byte-identity migration test pins) drops their inert scalar placement — there is no model to render.
 *
 * **Rebuild, not DROP COLUMN:** `minSdk` is 24 and `ALTER TABLE … DROP COLUMN` is SQLite 3.35 (Android
 * 12+) only, so the table is rebuilt: create the v19 table (the exact DDL the Room tooling exported to
 * `app/schemas/.../19.json`, renamed to a temp table), copy every kept column verbatim, drop the old
 * table, rename, and recreate all six indices. The primary key is preserved; the table has no foreign
 * keys. No survey field (lat/lon/alt or any quality field) is read or written.
 */
val MIGRATION_18_19 = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // 1. Freeze any remaining model-linked scalar-only placement into the canonical columns. The JOIN
        //    reaches only rows whose model still exists; `attempted` records each so the §6 guard below can
        //    confirm every reached row was actually frozen before the scalar columns are dropped.
        val updates = ArrayList<Pair<String, CanonicalPlacement.Columns>>()
        val attempted = ArrayList<Pair<String, String?>>()
        db.query(
            "SELECT c.id, c.modelScale, c.modelYawDeg, c.modelPitchDeg, c.modelRollDeg, c.modelVerticalOffsetM, " +
                "c.modelOriginOffsetXM, c.modelOriginOffsetYM, c.modelOriginOffsetZM, c.modelPlacementOrigin, " +
                "c.modelMoveEastM, c.modelMoveNorthM, c.modelMoveUpM, " +
                "m.defaultScale, m.defaultYawDeg, m.originOffsetXM, m.originOffsetYM, m.originOffsetZM, c.modelId " +
                "FROM coordinates c JOIN models m ON c.modelId = m.id " +
                "WHERE c.modelQuatW IS NULL AND c.modelQuatX IS NULL AND c.modelQuatY IS NULL AND c.modelQuatZ IS NULL " +
                "AND c.modelAdjScale IS NULL AND c.modelAdjEusXM IS NULL AND c.modelAdjEusYM IS NULL AND c.modelAdjEusZM IS NULL",
        ).use { cursor ->
            fun dN(i: Int): Double? = if (cursor.isNull(i)) null else cursor.getDouble(i)
            fun sN(i: Int): String? = if (cursor.isNull(i)) null else cursor.getString(i)
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                attempted += id to sN(18)
                runCatching {
                    val placement = PlacementResolution.resolve(
                        scale = dN(1), defaultScale = dN(13),
                        yawDeg = dN(2), defaultYawDeg = dN(14),
                        pitchDeg = dN(3), rollDeg = dN(4),
                        verticalOffsetM = dN(5),
                        originOffsetXM = dN(6), originOffsetYM = dN(7), originOffsetZM = dN(8),
                        defaultOriginOffsetXM = dN(15), defaultOriginOffsetYM = dN(16), defaultOriginOffsetZM = dN(17),
                        placementOrigin = sN(9),
                        moveEastM = dN(10), moveNorthM = dN(11), moveUpM = dN(12),
                    )
                    CanonicalPlacement.fromResolved(placement).toColumns()
                }.getOrNull()?.let { updates += id to it }
            }
        }
        for ((id, c) in updates) {
            db.execSQL(
                "UPDATE coordinates SET modelQuatW=?, modelQuatX=?, modelQuatY=?, modelQuatZ=?, " +
                    "modelAdjScale=?, modelAdjEusXM=?, modelAdjEusYM=?, modelAdjEusZM=? WHERE id=?",
                arrayOf<Any>(
                    c.quatW, c.quatX, c.quatY, c.quatZ, c.scale, c.eastUpSouthXM, c.eastUpSouthYM, c.eastUpSouthZM, id,
                ),
            )
        }

        // 1b. Fail-safe before the destructive drop (§6). Step 2 removes the seven scalar placement columns,
        //     so every row the freeze step ATTEMPTED (its model exists, so the JOIN reached it) must have been
        //     frozen. A reached row that produced no canonical columns means its conversion failed; dropping
        //     the scalar columns would then erase a placement that could have been preserved, so the migration
        //     ABORTS — Room rolls the whole transaction back and the v18 database (schema and data) is left
        //     intact. No default is ever substituted (that would reinterpret, not preserve). By construction
        //     `PlacementResolution.resolve` -> `CanonicalPlacement.of` is total, so this never fires today; it
        //     is the structural net against a future non-total conversion. Rows whose `modelId` no longer
        //     resolves to a model are deliberately NOT guarded here: the freeze JOIN never reached them and the
        //     established contract drops their inert scalar placement (no model to render). Diagnostics name
        //     the coordinate and model ids only, never the surveyed position.
        val frozen = updates.mapTo(HashSet()) { it.first }
        val unconverted = attempted.filter { it.first !in frozen }
        check(unconverted.isEmpty()) {
            "MIGRATION_18_19 aborted to preserve data: ${unconverted.size} model-linked coordinate(s) whose " +
                "model exists could not be frozen into the canonical placement columns, so dropping the scalar " +
                "columns would lose their placement. Resolve the issue, then retry the upgrade. " +
                "Affected (coordinate->model): ${unconverted.joinToString(", ") { "${it.first}->model:${it.second}" }}"
        }

        // 2. Rebuild `coordinates` without the seven superseded scalar columns (minSdk 24: no DROP COLUMN).
        //    This CREATE TABLE is the v19 schema the Room tooling exported (app/schemas/.../19.json),
        //    renamed to the temp table.
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `coordinates_new` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `altitude` REAL NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, `icon` TEXT NOT NULL, `color` INTEGER NOT NULL, " +
                "`provider` TEXT NOT NULL, `rtkStatus` TEXT, `satsUsed` INTEGER, `satsVisible` INTEGER, " +
                "`hdop` REAL, `vDop` REAL, `pDop` REAL, `horizontalAccuracyM` REAL, `verticalAccuracyM` REAL, " +
                "`correctionSource` TEXT, `correctionAgeS` REAL, `correctionStationId` TEXT, `speedMps` REAL, " +
                "`courseDeg` REAL, `timestampSource` TEXT, `multipathIndex` REAL, `altitudeMsl` REAL, " +
                "`geoidSeparationM` REAL, `antennaHeightM` REAL, `crsEpsg` INTEGER, `easting` REAL, " +
                "`northing` REAL, `utmZone` TEXT, `note` TEXT, `captureMethod` TEXT, `averagedSamples` INTEGER, " +
                "`averageDurationMs` INTEGER, `stdLatM` REAL, `stdLonM` REAL, `stdAltM` REAL, `sourceDevice` TEXT, " +
                "`appVersion` TEXT, `modelId` TEXT, `iconKey` TEXT, `renderEnabled` INTEGER NOT NULL DEFAULT 1, " +
                "`createdAt` INTEGER NOT NULL DEFAULT 0, `updatedAt` INTEGER NOT NULL DEFAULT 0, " +
                "`modelVerticalOffsetM` REAL, `modelOriginOffsetXM` REAL, `modelOriginOffsetYM` REAL, " +
                "`modelOriginOffsetZM` REAL, `modelPlacementOrigin` TEXT, `sourceFrame` TEXT, `receiverFrame` TEXT, " +
                "`coordinateEpoch` REAL, `orthometricHeightSource` TEXT, `orthometricModel` TEXT, " +
                "`measurementSummaryJson` TEXT, `modelQuatW` REAL, `modelQuatX` REAL, `modelQuatY` REAL, " +
                "`modelQuatZ` REAL, `modelAdjScale` REAL, `modelAdjEusXM` REAL, `modelAdjEusYM` REAL, " +
                "`modelAdjEusZM` REAL, PRIMARY KEY(`id`))",
        )
        val keptColumns = "`id`, `name`, `latitude`, `longitude`, `altitude`, `timestamp`, `icon`, `color`, " +
            "`provider`, `rtkStatus`, `satsUsed`, `satsVisible`, `hdop`, `vDop`, `pDop`, `horizontalAccuracyM`, " +
            "`verticalAccuracyM`, `correctionSource`, `correctionAgeS`, `correctionStationId`, `speedMps`, " +
            "`courseDeg`, `timestampSource`, `multipathIndex`, `altitudeMsl`, `geoidSeparationM`, `antennaHeightM`, " +
            "`crsEpsg`, `easting`, `northing`, `utmZone`, `note`, `captureMethod`, `averagedSamples`, " +
            "`averageDurationMs`, `stdLatM`, `stdLonM`, `stdAltM`, `sourceDevice`, `appVersion`, `modelId`, " +
            "`iconKey`, `renderEnabled`, `createdAt`, `updatedAt`, `modelVerticalOffsetM`, `modelOriginOffsetXM`, " +
            "`modelOriginOffsetYM`, `modelOriginOffsetZM`, `modelPlacementOrigin`, `sourceFrame`, `receiverFrame`, " +
            "`coordinateEpoch`, `orthometricHeightSource`, `orthometricModel`, `measurementSummaryJson`, " +
            "`modelQuatW`, `modelQuatX`, `modelQuatY`, `modelQuatZ`, `modelAdjScale`, `modelAdjEusXM`, " +
            "`modelAdjEusYM`, `modelAdjEusZM`"
        db.execSQL("INSERT INTO `coordinates_new` ($keptColumns) SELECT $keptColumns FROM `coordinates`")
        db.execSQL("DROP TABLE `coordinates`")
        db.execSQL("ALTER TABLE `coordinates_new` RENAME TO `coordinates`")

        // 3. Recreate every index the v19 schema declares (names verbatim from the exported schema).
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_timestamp` ON `coordinates` (`timestamp`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_provider` ON `coordinates` (`provider`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_latitude_longitude` ON `coordinates` (`latitude`, `longitude`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_rtkStatus` ON `coordinates` (`rtkStatus`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_icon` ON `coordinates` (`icon`)")
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_coordinates_horizontalAccuracyM` ON `coordinates` (`horizontalAccuracyM`)")
    }
}
