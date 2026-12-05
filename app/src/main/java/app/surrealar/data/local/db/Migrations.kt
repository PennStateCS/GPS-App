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
