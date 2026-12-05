package app.surrealar.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.test.core.app.ApplicationProvider
import app.surrealar.ui.openinar.resolve
import app.surrealar.ui.openinar.placement.AuthoritativePlacement
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.ResolvedModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import io.github.pennstatecs.geokit.gnss.model.Provider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * JVM (Robolectric) counterpart of the instrumented MigrationTest: builds a real SQLite file at an old
 * version from the exported schema JSON in app/schemas, seeds it, then opens it with Room and the
 * production migration chain. Room validates the migrated tables against the current entities, so a
 * migration that produces the wrong schema fails here; the assertions check the saved data survives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationsRobolectricTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val opened = mutableListOf<AppDatabase>()

    /** Same chain, same order as AppDatabase.getDatabase. */
    private val allMigrations: Array<Migration> = arrayOf(
        MIGRATION_2_3, MIGRATION_3_4, Migration4To5(), MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8,
        MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19,
    )

    @Before fun clean() { ctx.databaseList().forEach { ctx.deleteDatabase(it) } }

    @After fun close() { opened.forEach { it.close() } }

    private fun schemaJson(version: Int): JSONObject {
        val rel = "schemas/app.surrealar.data.local.db.AppDatabase/$version.json"
        val file = listOf(File(rel), File("app/$rel")).firstOrNull { it.isFile }
            ?: error("exported schema $rel not found (cwd=${File(".").absolutePath})")
        return JSONObject(file.readText())
    }

    /** Creates [name] exactly as Room would have at [schemaVersion], then stamps it [userVersion]. */
    private fun createAt(name: String, schemaVersion: Int, userVersion: Int = schemaVersion, seed: (SQLiteDatabase) -> Unit) {
        val database = schemaJson(schemaVersion).getJSONObject("database")
        val path = ctx.getDatabasePath(name).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
            val entities = database.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                db.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = e.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = database.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            seed(db)
            db.version = userVersion
        }
    }

    private fun openMigrated(name: String): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, name)
            .addMigrations(*allMigrations)
            .allowMainThreadQueries()
            .build()
            .also { opened += it }

    private fun SQLiteDatabase.insertBasicCoordinate(id: String, icon: String, ts: Long, provider: String = "INTERNAL") =
        execSQL(
            "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider) " +
                "VALUES (?,?,?,?,?,?,?,?,?)",
            arrayOf<Any>(id, "Pt $id", 41.246813579246813, -75.88112233445566, 187.12345678901234, ts, icon, -1, provider),
        )

    private fun SQLiteDatabase.insertBasicModel(id: String) =
        execSQL(
            "INSERT INTO models (id,name,fileName,filePath,fileSize,dateAdded) VALUES (?,?,?,?,?,?)",
            arrayOf<Any>(id, "Model $id", "$id.glb", "/models/$id.glb", 4_000_000_000L, 77L),
        )

    @Test
    fun everyExportedVersion_migratesToCurrent_andKeepsItsRows() = runBlocking {
        for (v in 3..18) {
            val name = "from-$v.db"
            createAt(name, v) { db ->
                db.insertBasicCoordinate("c$v", "ic_pin", 1_000L + v)
                db.insertBasicModel("m$v")
            }
            val room = openMigrated(name)
            val c = room.coordinateDao().getById("c$v") ?: error("coordinate lost migrating from v$v")
            assertEquals("v$v lat", 41.246813579246813, c.latitude, 0.0)
            assertEquals("v$v lon", -75.88112233445566, c.longitude, 0.0)
            assertEquals("v$v alt", 187.12345678901234, c.altitude, 0.0)
            assertEquals(1_000L + v, c.timestamp)
            val m = room.modelDao().getModelById("m$v") ?: error("model lost migrating from v$v")
            assertEquals(4_000_000_000L, m.fileSize)
            assertEquals("/models/m$v.glb", m.filePath)
            assertEquals(19, room.openHelper.readableDatabase.version)
            room.close()
        }
    }

    @Test
    fun migrate18To19_freezesUnfrozenModelPlacement_soItIsNotLostWhenScalarColumnsDrop() = runBlocking {
        // §6 "freeze first (no placement lost)": a model-linked row whose model still exists but whose
        // canonical columns are NULL (as if it predated the v18 freeze) carries a meaningful scalar
        // placement. MIGRATION_18_19 must freeze it into the canonical columns BEFORE dropping the scalar
        // columns, so the placement survives the drop rather than being silently discarded.
        createAt("preserve-18.db", schemaVersion = 18) { db ->
            db.insertBasicCoordinate("placed", "ic_pin", 100L)
            db.insertBasicModel("mdl")
            db.execSQL("UPDATE coordinates SET modelId=?, modelScale=?, modelYawDeg=? WHERE id=?",
                arrayOf<Any>("mdl", 2.0, 30.0, "placed"))
        }

        val room = openMigrated("preserve-18.db") // db is at v18, so only MIGRATION_18_19 runs
        val sql = room.openHelper.readableDatabase
        assertEquals(19, sql.version)
        sql.query(
            "SELECT modelQuatW,modelQuatX,modelQuatY,modelQuatZ,modelAdjScale,modelAdjEusXM,modelAdjEusYM,modelAdjEusZM " +
                "FROM coordinates WHERE id='placed'",
        ).use { c ->
            assertTrue("placed row present", c.moveToFirst())
            fun d(i: Int): Double? = if (c.isNull(i)) null else c.getDouble(i)
            val state = CanonicalPlacement.readColumns(d(0), d(1), d(2), d(3), d(4), d(5), d(6), d(7))
            assertTrue("meaningful placement was frozen, was $state", state is CanonicalPlacement.ColumnState.Present)
            val p = (state as CanonicalPlacement.ColumnState.Present).placement
            assertEquals("scale preserved", 2.0, p.scale, 1e-6)
            assertEquals("yaw preserved", 30.0, p.displayEulerDeg().first, 1e-4)
        }
    }

    @Test
    fun migrate18To19_dropsInertPlacementForDanglingModel_withoutAborting() = runBlocking {
        // A row whose modelId no longer resolves to a model is NOT guarded: the freeze JOIN never reaches it
        // and the established contract drops its inert scalar placement (there is no model to render). The
        // migration must complete — never abort — and keep the modelId while the scalar columns are gone.
        createAt("dangling-18.db", schemaVersion = 18) { db ->
            db.insertBasicCoordinate("dangling", "ic_pin", 4242L)
            db.execSQL("UPDATE coordinates SET modelId=?, modelScale=?, modelYawDeg=? WHERE id=?",
                arrayOf<Any>("ghost-model", 2.5, 37.0, "dangling"))
        }

        val room = openMigrated("dangling-18.db")
        val sql = room.openHelper.readableDatabase
        assertEquals(19, sql.version)
        assertEquals("ghost-model", room.coordinateDao().getById("dangling")!!.modelId)
        sql.query("SELECT modelQuatW,modelAdjScale FROM coordinates WHERE id='dangling'").use { c ->
            assertTrue("dangling row present", c.moveToFirst())
            assertTrue("no canonical placement frozen for a dangling model", c.isNull(0) && c.isNull(1))
        }
    }

    @Test
    fun fromVersion2_runsTheWholeChain() = runBlocking {
        // No v2 schema was exported; v2 -> v3 only added an index, so the v3 tables stand in for v2.
        createAt("from-2.db", schemaVersion = 3, userVersion = 2) { it.insertBasicCoordinate("old", "model:m1", 5L) }
        val room = openMigrated("from-2.db")
        val c = room.coordinateDao().getById("old")!!
        assertEquals("m1", c.modelId)
        room.openHelper.readableDatabase.query(
            "SELECT name FROM sqlite_master WHERE type='index' AND name='index_coordinates_rtkStatus'"
        ).use { assertTrue(it.moveToFirst()) }
    }

    @Test
    fun fromVersion3_keepsEverySurveyField_andBackfillsNewColumns() = runBlocking {
        createAt("full-3.db", 3) { db ->
            db.execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider," +
                    "rtkStatus,satsUsed,satsVisible,hdop,vDop,pDop,horizontalAccuracyM,verticalAccuracyM," +
                    "correctionSource,correctionAgeS,correctionStationId,speedMps,courseDeg,timestampSource," +
                    "multipathIndex,altitudeMsl,geoidSeparationM,crsEpsg,easting,northing,utmZone,note," +
                    "averagedSamples,averageDurationMs,stdLatM,stdLonM,stdAltM,sourceDevice,appVersion) VALUES " +
                    "(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                arrayOf<Any>(
                    "s", "Survey", 41.1, -75.9, 0.0, 1_763_900_000_123L, "model:bridge", 255, "RS2_TCP",
                    "FIX", 22, 30, 0.7, 0.9, 1.1, 0.012, 0.021,
                    "NTRIP", 1.5, "PAWB", 0.01, 181.5, "NMEA_ZDA",
                    0.2, -32.0, 32.0, 6318, 2_455_000.25, 389_000.75, "18T", "note, with comma",
                    600, 600_000L, 0.003, 0.004, 0.008, "Reach RS2+", "1.0",
                ),
            )
            db.insertBasicCoordinate("pin", "ic_star", 99L, provider = "rs2-external")
            db.insertBasicModel("bridge")
        }
        val room = openMigrated("full-3.db")
        val s = room.coordinateDao().getById("s")!!
        assertEquals(0.0, s.altitude, 0.0)               // a real 0 m stays 0 m
        assertEquals(-32.0, s.altitudeMsl!!, 0.0)
        assertEquals(32.0, s.geoidSeparationM!!, 0.0)
        assertEquals(Provider.EXTERNAL_TCP, s.provider)  // legacy token still reads back
        assertEquals(22, s.satsUsed)
        assertEquals(0.012, s.horizontalAccuracyM!!, 0.0)
        assertEquals(6318, s.crsEpsg)
        assertEquals("18T", s.utmZone)
        assertEquals("note, with comma", s.note)
        assertEquals(600_000L, s.averageDurationMs)
        assertEquals("Reach RS2+", s.sourceDevice)
        // v6 / v10 / v11 / v12 / v13 columns
        assertEquals(null, s.captureMethod)
        assertEquals("bridge", s.modelId)
        assertEquals(null, s.iconKey)
        assertTrue(s.renderEnabled)
        assertEquals(1_763_900_000_123L, s.createdAt)
        assertEquals(1_763_900_000_123L, s.updatedAt)
        assertEquals(null, s.antennaHeightM)
        assertEquals(null, s.modelPlacementOrigin)
        // 's' is model-linked (icon "model:bridge" → modelId "bridge") with no explicit override, so the
        // v17->v18 freeze captured the model default (scale 1.0, yaw 0°) into the canonical columns, carried
        // through v19 (which drops only the scalar columns).
        val sCanonical = CanonicalPlacement.fromColumns(
            s.modelQuatW, s.modelQuatX, s.modelQuatY, s.modelQuatZ,
            s.modelAdjScale, s.modelAdjEusXM, s.modelAdjEusYM, s.modelAdjEusZM,
        ) ?: error("model-linked row should be frozen to its model default")
        assertEquals(1.0, sCanonical.scale, 1e-9)
        assertEquals(0.0, sCanonical.displayEulerDeg().first, 1e-9)
        // v14 provenance: unknown for every legacy row
        assertEquals(null, s.sourceFrame)
        assertEquals(null, s.receiverFrame)
        assertEquals(null, s.coordinateEpoch)
        assertEquals(null, s.orthometricHeightSource)
        assertEquals(null, s.orthometricModel)

        val pin = room.coordinateDao().getById("pin")!!
        assertEquals(Provider.EXTERNAL_TCP, pin.provider)
        assertEquals(null, pin.modelId)
        assertEquals("ic_star", pin.iconKey)
        assertEquals(99L, pin.createdAt)

        val m = room.modelDao().getModelById("bridge")!!
        assertEquals(null, m.thumbnailFilePath)
        assertEquals(null, m.embeddedLatitude)
        assertTrue(m.isValid)
        assertEquals(1.0, m.defaultScale, 0.0)
        assertEquals(0.0, m.originOffsetZM, 0.0)
        assertEquals(null, m.boundingBoxJson)
    }

    @Test
    fun fromVersion12_freezesScalarPlacementIntoCanonical_andKeepsAnchoring() = runBlocking {
        createAt("from-12.db", 12) { db ->
            db.execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider," +
                    "modelId,renderEnabled,createdAt,updatedAt,modelScale,modelYawDeg,antennaHeightM,modelPlacementOrigin) " +
                    "VALUES ('p','Placed',41.0,-76.0,300.5,10,'ic_pin',0,'EXTERNAL_TCP','m1',0,11,12,2.5,-45.0,1.8,'BOTTOM_CENTER')"
            )
            db.insertBasicModel("m1")   // the model must exist for the freeze to resolve the placement
        }
        val room = openMigrated("from-12.db")
        val p = room.coordinateDao().getById("p")!!
        assertEquals("m1", p.modelId)
        assertEquals(false, p.renderEnabled)
        assertEquals(11L, p.createdAt)
        assertEquals(12L, p.updatedAt)
        assertEquals(1.8, p.antennaHeightM!!, 0.0)
        assertEquals("BOTTOM_CENTER", p.modelPlacementOrigin)
        // The scalar placement (scale 2.5, yaw −45°) was frozen into the canonical columns by the
        // v17->v18 freeze and carried through v19, which drops the scalar columns.
        val canonical = CanonicalPlacement.fromColumns(
            p.modelQuatW, p.modelQuatX, p.modelQuatY, p.modelQuatZ,
            p.modelAdjScale, p.modelAdjEusXM, p.modelAdjEusYM, p.modelAdjEusZM,
        ) ?: error("placement was not frozen into the canonical representation")
        assertEquals(2.5, canonical.scale, 1e-9)
        assertEquals(-45.0, canonical.displayEulerDeg().first, 1e-4)
    }

    @Test
    fun migratedDatabase_carriesTheCurrentIdentityHash() {
        createAt("hash.db", 9) { it.insertBasicCoordinate("h", "ic_pin", 1L) }
        val room = openMigrated("hash.db")
        val expected = schemaJson(19).getJSONObject("database").getString("identityHash")
        room.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use {
            assertTrue(it.moveToFirst())
            assertEquals(expected, it.getString(0))
        }
    }

    // ── v13 -> v14: provenance columns, ADD COLUMN only ──────────────────────────────────────────────

    /** Column names of [table] in the exported schema [version], in schema order. */
    private fun schemaColumns(version: Int, table: String): List<String> {
        val entities = schemaJson(version).getJSONObject("database").getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val e = entities.getJSONObject(i)
            if (e.getString("tableName") != table) continue
            val fields = e.getJSONArray("fields")
            return (0 until fields.length()).map { fields.getJSONObject(it).getString("columnName") }
        }
        error("table $table not in schema $version")
    }

    /**
     * Every cell of [columns] as its SQLite storage class plus exact value (REAL as raw IEEE bits),
     * row by row in id order — equal snapshots mean byte-identical stored values.
     */
    private fun snapshot(query: (String) -> android.database.Cursor, table: String, columns: List<String>): List<String> =
        query("SELECT ${columns.joinToString(",")} FROM $table ORDER BY id").use { c ->
            val rows = mutableListOf<String>()
            while (c.moveToNext()) {
                rows += columns.indices.joinToString(" | ") { i ->
                    when (c.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> "${columns[i]}=NULL"
                        android.database.Cursor.FIELD_TYPE_INTEGER -> "${columns[i]}=I:${c.getLong(i)}"
                        android.database.Cursor.FIELD_TYPE_FLOAT ->
                            "${columns[i]}=R:${java.lang.Double.doubleToRawLongBits(c.getDouble(i))}"
                        android.database.Cursor.FIELD_TYPE_STRING -> "${columns[i]}=S:${c.getString(i)}"
                        else -> "${columns[i]}=B:${c.getBlob(i).joinToString("") { "%02x".format(it) }}"
                    }
                }
            }
            rows
        }

    private val v14ProvenanceColumns =
        listOf("sourceFrame", "receiverFrame", "coordinateEpoch", "orthometricHeightSource", "orthometricModel")

    /** One v13 row with every column set to a distinctive value (awkward doubles on purpose). */
    private fun SQLiteDatabase.insertFullV13Coordinate(id: String) {
        val cols = schemaColumns(13, "coordinates")
        val special = mapOf<String, Any>(
            "id" to id, "provider" to "EXTERNAL_TCP", "rtkStatus" to "FIX", "correctionSource" to "NTRIP",
            "timestampSource" to "NMEA_ZDA", "renderEnabled" to 0L, "modelPlacementOrigin" to "CUSTOM",
            "latitude" to 41.246813579246813, "longitude" to -75.88112233445566, "altitude" to 0.1 + 0.2,
            "altitudeMsl" to Math.nextUp(219.4567), "geoidSeparationM" to -33.000000000000007,
            "timestamp" to 1_763_900_000_123L, "crsEpsg" to 6319L, "color" to 0x80FF00AA.toInt().toLong(),
            "averageDurationMs" to 5_000_000_000L,
        )
        val types = schemaJson(13).getJSONObject("database").getJSONArray("entities").let { arr ->
            val e = (0 until arr.length()).map { arr.getJSONObject(it) }.first { it.getString("tableName") == "coordinates" }
            val f = e.getJSONArray("fields")
            (0 until f.length()).associate { f.getJSONObject(it).getString("columnName") to f.getJSONObject(it).getString("affinity") }
        }
        val values = cols.mapIndexed { i, col ->
            special[col] ?: when (types.getValue(col)) {
                "REAL" -> 1.0 / (i + 3)                    // e.g. 0.333…, never exactly representable
                "INTEGER" -> 1_000_000_007L * (i + 1)
                else -> "v13 $col ° ✓, \"q\""
            }
        }
        execSQL(
            "INSERT INTO coordinates (${cols.joinToString(",")}) VALUES (${cols.joinToString(",") { "?" }})",
            values.toTypedArray(),
        )
    }

    @Test
    fun fromVersion13_keepsEveryStoredValueByteIdentical_andProvenanceIsNull() = runBlocking {
        // v19 drops the seven scalar placement columns, so byte-identity is asserted over the retained
        // columns; the dropped columns are checked to exist at v13 and to be gone after v19 below.
        val droppedV19 = setOf("modelScale", "modelYawDeg", "modelPitchDeg", "modelRollDeg",
            "modelMoveEastM", "modelMoveNorthM", "modelMoveUpM")
        val coordCols = schemaColumns(13, "coordinates")
        val keptCoordCols = coordCols.filterNot { it in droppedV19 }
        assertEquals("every v19-dropped column exists at v13", 7, coordCols.count { it in droppedV19 })
        val modelCols = schemaColumns(13, "models")
        var coordsBefore = emptyList<String>()
        var modelsBefore = emptyList<String>()
        createAt("from-13.db", 13) { db ->
            db.insertFullV13Coordinate("a-full")
            db.insertBasicCoordinate("b-nulls", "ic_pin", 7L)               // every optional column NULL
            db.insertBasicCoordinate("c-legacy", "model:m13", 8L, provider = "rs2-external")
            db.execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,crsEpsg) " +
                    "VALUES ('d-crs-null','No CRS',40.0,-77.0,-0.0,9,'',0,'INTERNAL',NULL)"
            )
            db.insertBasicModel("m13")
            coordsBefore = snapshot({ db.rawQuery(it, null) }, "coordinates", keptCoordCols)
            modelsBefore = snapshot({ db.rawQuery(it, null) }, "models", modelCols)
        }
        assertEquals(4, coordsBefore.size)

        val room = openMigrated("from-13.db")
        val sql = room.openHelper.readableDatabase
        assertEquals(19, sql.version)
        // Every retained column is byte-identical; the seven scalar placement columns were dropped by v19.
        assertEquals(coordsBefore, snapshot({ sql.query(it) }, "coordinates", keptCoordCols))
        assertEquals(modelsBefore, snapshot({ sql.query(it) }, "models", modelCols))

        // New columns: NULL on every row (no back-fill), nullable, no default.
        sql.query("SELECT ${v14ProvenanceColumns.joinToString(",")} FROM coordinates").use { c ->
            var rows = 0
            while (c.moveToNext()) {
                rows++
                for (i in v14ProvenanceColumns.indices) assertTrue("${v14ProvenanceColumns[i]} not NULL", c.isNull(i))
            }
            assertEquals(4, rows)
        }
        sql.query("PRAGMA table_info(coordinates)").use { c ->
            val seen = mutableMapOf<String, Pair<Int, String?>>()
            while (c.moveToNext()) {
                seen[c.getString(c.getColumnIndexOrThrow("name"))] =
                    c.getInt(c.getColumnIndexOrThrow("notnull")) to c.getString(c.getColumnIndexOrThrow("dflt_value"))
            }
            for (col in v14ProvenanceColumns) assertEquals("$col nullable, no default", 0 to null, seen[col])
            for (col in droppedV19) assertTrue("$col dropped by v19", col !in seen)
            // v13 columns − 7 (v19 dropped) + 5 (v14 provenance) + 1 (v15 measurementSummaryJson) + 8 (v18 canonical).
            assertEquals(coordCols.size - droppedV19.size + v14ProvenanceColumns.size + 1 + 8, seen.size)
        }

        // Room maps the migrated rows (schema validated) and unknown stays unknown.
        val full = room.coordinateDao().getById("a-full")!!
        assertEquals(java.lang.Double.doubleToRawLongBits(0.1 + 0.2), java.lang.Double.doubleToRawLongBits(full.altitude))
        assertEquals(6319, full.crsEpsg)
        assertEquals(null, full.sourceFrame)
        assertEquals(null, full.receiverFrame)
        assertEquals(null, full.coordinateEpoch)
        assertEquals(null, full.orthometricHeightSource)
        assertEquals(null, full.orthometricModel)
        assertEquals(Provider.EXTERNAL_TCP, room.coordinateDao().getById("c-legacy")!!.provider)
        assertEquals(null, room.coordinateDao().getById("d-crs-null")!!.crsEpsg)
    }

    @Test
    fun afterMigrationTo14_provenanceIsWrittenAndReadBack() = runBlocking {
        createAt("w-13.db", 13) { it.insertBasicCoordinate("old", "ic_pin", 1L) }
        val room = openMigrated("w-13.db")
        val dao = room.coordinateDao()
        val old = dao.getById("old")!!
        val captured = old.copy(
            id = "new", sourceFrame = "wgs84-as-itrf2014", receiverFrame = "nad83-2011",
            coordinateEpoch = 2026.8986301369863, orthometricHeightSource = "RECEIVER_GGA", orthometricModel = null,
        )
        dao.insert(captured)
        assertEquals(captured, dao.getById("new"))
        assertEquals(old, dao.getById("old"))   // the legacy row is untouched
    }

    @Test
    fun migrations_declareAContiguousChain() {
        val steps = allMigrations.map { it.startVersion to it.endVersion }
        assertEquals((2 until 19).map { it to it + 1 }, steps)
    }

    // ── v17 -> v18: freeze existing model placements into the canonical quaternion representation ──────

    private fun SQLiteDatabase.insertModelWithDefaults(id: String) = execSQL(
        "INSERT INTO models (id,name,fileName,filePath,fileSize,dateAdded,defaultScale,defaultYawDeg," +
            "originOffsetXM,originOffsetYM,originOffsetZM) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
        arrayOf<Any>(id, "Model $id", "$id.glb", "/models/$id.glb", 1_000L, 7L, 1.5, 10.0, 0.2, -0.1, 0.4),
    )

    /**
     * §11: the migration must freeze every existing model-linked placement into the canonical
     * representation so the model's physical position is preserved. We verify by reconstructing the
     * renderer transform from the frozen quaternion columns and comparing both the full correction
     * matrix and transformed model points against the legacy scalar placement — a point comparison, not
     * a field comparison. A null-override row inherits the model defaults; a row with no model stays unset.
     */
    @Test
    fun fromVersion17_freezesModelPlacements_preservingPhysicalPosition() = runBlocking {
        createAt("from-17.db", 17) { db ->
            db.insertModelWithDefaults("m1")
            // Fully-overridden placement, non-default on every axis.
            db.execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,modelId," +
                    "modelScale,modelYawDeg,modelPitchDeg,modelRollDeg,modelVerticalOffsetM," +
                    "modelOriginOffsetXM,modelOriginOffsetYM,modelOriginOffsetZM,modelPlacementOrigin," +
                    "modelMoveEastM,modelMoveNorthM,modelMoveUpM) VALUES " +
                    "('placed','P',41.0,-76.0,10.0,100,'',0,'INTERNAL','m1',2.0,30.0,5.0,-8.0,0.15,1.25,-0.5,3.0,'BOTTOM_CENTER',1.2,-0.7,0.3)",
            )
            // Linked but no overrides → inherits the model defaults.
            db.execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,modelId) " +
                    "VALUES ('inherit','I',42.0,-77.0,11.0,200,'',0,'INTERNAL','m1')",
            )
            // No model → placement left unset.
            db.insertBasicCoordinate("nomodel", "ic_pin", 300L)
        }
        val room = openMigrated("from-17.db")
        val dao = room.coordinateDao()
        val model = room.modelDao().getModelById("m1")!!
        assertEquals(19, room.openHelper.readableDatabase.version)

        // A representative bounds (structure far from its origin exercises anchorPoint + nudge).
        val bounds = ModelBounds.fromMinMax(43.56f, 132.13f, -72.29f, 52.74f, 137.16f, -64.15f)
        val maxHalf = maxOf(bounds.size.x, bounds.size.y, bounds.size.z) / 2f
        val probes = listOf(Vec3(44f, 133f, -70f), Vec3(50f, 136f, -66f), Vec3(48.1f, 134.7f, -68.2f))

        for (id in listOf("placed", "inherit")) {
            val e = dao.getById(id)!!
            val canonical = CanonicalPlacement.fromColumns(
                e.modelQuatW, e.modelQuatX, e.modelQuatY, e.modelQuatZ,
                e.modelAdjScale, e.modelAdjEusXM, e.modelAdjEusYM, e.modelAdjEusZM,
            ) ?: error("$id was not frozen into the canonical representation")
            val resolved: ModelPlacement = ModelPlacement.resolve(e, model)
            val expected = ResolvedModelTransform(bounds, resolved, 1f, maxHalf).correctionMatrix()
            val actual = AuthoritativePlacement.fromCanonical(
                canonical, bounds, 1f, resolved.placementOrigin,
                Vec3(resolved.originOffsetXM, resolved.originOffsetYM, resolved.originOffsetZM),
                resolved.verticalOffsetM, maxHalf,
            ).rendererColumnMajor()
            for (i in 0 until 16) {
                val s = maxOf(1.0, kotlin.math.abs(expected[i].toDouble()))
                assertTrue("$id matrix element $i: ${expected[i]} vs ${actual[i]}",
                    kotlin.math.abs(expected[i].toDouble() - actual[i].toDouble()) / s <= 1e-3)
            }
            // Transformed model points coincide (the physical position is preserved).
            for (p in probes) {
                val ex = io.github.pennstatecs.geokit.ar.frame.ArFrames.transformPoint(expected, p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
                val ac = io.github.pennstatecs.geokit.ar.frame.ArFrames.transformPoint(actual, p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
                for (k in 0..2) assertEquals("$id point axis $k", ex[k], ac[k], 1e-3)
            }
        }

        // The inherited row froze the model defaults (scale 1.5, yaw 10°), not the hard defaults.
        val inherit = CanonicalPlacement.fromColumns(
            dao.getById("inherit")!!.let { it.modelQuatW }, dao.getById("inherit")!!.modelQuatX,
            dao.getById("inherit")!!.modelQuatY, dao.getById("inherit")!!.modelQuatZ,
            dao.getById("inherit")!!.modelAdjScale, dao.getById("inherit")!!.modelAdjEusXM,
            dao.getById("inherit")!!.modelAdjEusYM, dao.getById("inherit")!!.modelAdjEusZM,
        )!!
        assertEquals(1.5, inherit.scale, 1e-9)
        val (yaw, pitch, roll) = inherit.displayEulerDeg()
        assertEquals(10.0, yaw, 1e-6); assertEquals(0.0, pitch, 1e-6); assertEquals(0.0, roll, 1e-6)

        // A coordinate with no model is left unset (null canonical columns).
        val none = dao.getById("nomodel")!!
        assertTrue(none.modelQuatW == null && none.modelAdjScale == null && none.modelAdjEusXM == null)
    }
}
