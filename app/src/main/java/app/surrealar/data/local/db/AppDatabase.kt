package app.surrealar.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import app.surrealar.BuildConfig
import app.surrealar.data.local.dao.CoordinateDao
import app.surrealar.data.local.dao.ModelDao
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.data.local.entity.ModelEntity
import app.surrealar.data.local.entity.PlacementSaveReceipt

/**
 * The single Room database — source of truth for saved **coordinates** and imported **model
 * metadata**. Settings are NOT stored here (they live in the DataStore; see
 * `app.surrealar.data.settings`).
 *
 * Invariants:
 * - There is exactly one connection per process; obtain it through Hilt (`DatabaseModule`) which
 *   delegates to [getDatabase]. Do not open a second builder.
 * - The migration chain is contiguous and **additive**; every version bump must preserve all saved
 *   field data (see `Migrations.kt`). The destructive fallback runs only when a developer opts in
 *   with the `ALLOW_DESTRUCTIVE_MIGRATION` Gradle property (off by default, also in debug).
 */
@Database(
    entities = [CoordinateEntity::class, ModelEntity::class, PlacementSaveReceipt::class, app.surrealar.data.local.entity.RegistrationGeneration::class],
    // Schema history (see exported JSON in app/schemas):
    // v3->v4 and v6->v7: version bumps with no schema change (no-op migration bridges).
    // v5: models table gained thumbnail columns.
    // v8: models table gained embedded-location columns.
    // v9: added indices on rtkStatus, icon, horizontalAccuracyM for faster filtering.
    // v10: coordinates gained explicit model association (modelId/iconKey/renderEnabled,
    //      createdAt/updatedAt) + per-coordinate model placement; models gained health
    //      (checksum/isValid/validationErrorsJson) + default placement/units metadata.
    // v11: coordinates gained antennaHeightM (pole/antenna offset applied at capture, provenance).
    // v12: coordinates gained modelPlacementOrigin (AR model placement preset; NULL = CENTER).
    // v13: coordinates gained modelMoveEastM/NorthM/UpM (AR move-model offset; NULL = not moved).
    // v14: coordinates gained provenance: sourceFrame, receiverFrame, coordinateEpoch,
    //      orthometricHeightSource, orthometricModel (all nullable; NULL = unknown/legacy).
    // v15: coordinates gained measurementSummaryJson (per-capture measurement-origin counts,
    //      bounded JSON via MeasurementSummaryCodec; nullable, NULL = unknown/legacy).
    // v16: durable receipts for atomic AR placement saves.
    // v17: persistent registration generation, invalidated by coordinate backup imports.
    // v18: canonical model placement (Phase 2, Milestone B) — coordinates gained the durable
    //      quaternion/scale/EUS-translation columns (modelQuat*, modelAdjScale, modelAdjEus*M);
    //      existing model-linked placements frozen into them, legacy scalar columns retained as a
    //      read fallback for this version.
    // v19: dropped the seven superseded scalar model-placement columns (modelScale, modelYawDeg/
    //      PitchDeg/RollDeg, modelMoveEastM/NorthM/UpM) via a table rebuild; the canonical columns are
    //      the sole placement authority. Anchoring metadata (modelPlacementOrigin, modelOriginOffset*M,
    //      modelVerticalOffsetM) is retained.
    version = 19,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun coordinateDao(): CoordinateDao
    abstract fun modelDao(): ModelDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context): AppDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                )
                    // Full, contiguous migration chain v2 -> v19. Every step has an explicit
                    // migration (3->4 and 6->7 are documented no-op bridges), so release builds
                    // upgrade existing installs without ever losing saved coordinates/models.
                    .addMigrations(
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        Migration4To5(),
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12,
                        MIGRATION_12_13,
                        MIGRATION_13_14,
                        MIGRATION_14_15,
                        MIGRATION_15_16,
                        MIGRATION_16_17,
                        MIGRATION_17_18,
                        MIGRATION_18_19
                    )
                    // Destructive fallback is OPT-IN only (Gradle property
                    // ALLOW_DESTRUCTIVE_MIGRATION, default false). Field testers run debug builds,
                    // so tying it to BuildConfig.DEBUG wiped their saved data on any schema
                    // mismatch. It only helps the pre-v2 floor (no schema exported before v3) and
                    // developers jumping between in-progress schema revisions.
                    .also { if (BuildConfig.ALLOW_DESTRUCTIVE_MIGRATION) it.fallbackToDestructiveMigration(dropAllTables = true) }
                    // Diagnostics only: logs open / migration / destructive reset (no schema change).
                    .addCallback(app.surrealar.util.diagnostics.DbDiagnostics.callback(context))
                    .build().also { INSTANCE = it }
            }
        private const val DATABASE_NAME = "surveying_app.db"
    }
}
