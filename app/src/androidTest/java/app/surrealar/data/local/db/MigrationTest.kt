package app.surrealar.data.local.db

import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented migration tests. These guard the most dangerous part of the schema work:
 * upgrading a real SQLite database must preserve user data and run the documented backfill.
 *
 * Requires a connected device/emulator (`./gradlew connectedDebugAndroidTest`). The exported
 * schemas in app/schemas are packaged as androidTest assets (see build.gradle.kts).
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    private val testDb = "migration-test"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @Test
    fun migrate9To10_preservesData_andBackfillsModelLink() {
        // Seed a v9 database: one model-linked coordinate (legacy icon), one icon coordinate, one model.
        helper.createDatabase(testDb, 9).apply {
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider) " +
                    "VALUES ('c1','Pt',41.0,-76.0,10.0,555,'model:m1',-1,'INTERNAL')"
            )
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider) " +
                    "VALUES ('c2','Pt2',42.0,-77.0,11.0,666,'ic_pin',-1,'INTERNAL')"
            )
            execSQL(
                "INSERT INTO models (id,name,fileName,filePath,fileSize,dateAdded) " +
                    "VALUES ('m1','M','m.glb','/m.glb',1,0)"
            )
            close()
        }

        // Run the migration and validate the resulting schema matches the exported v10 schema.
        val db = helper.runMigrationsAndValidate(testDb, 10, true, MIGRATION_9_10)

        // Legacy model row → modelId backfilled, iconKey null, createdAt seeded from timestamp.
        db.query("SELECT modelId, iconKey, createdAt, renderEnabled FROM coordinates WHERE id='c1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("m1", c.getString(0))
            assertTrue(c.isNull(1))
            assertEquals(555L, c.getLong(2))
            assertEquals(1, c.getInt(3))
        }

        // Icon row → iconKey backfilled, modelId null.
        db.query("SELECT modelId, iconKey FROM coordinates WHERE id='c2'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0))
            assertEquals("ic_pin", c.getString(1))
        }

        // Model defaults applied.
        db.query("SELECT defaultScale, isValid FROM models WHERE id='m1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(1.0, c.getDouble(0), 1e-9)
            assertEquals(1, c.getInt(1))
        }
        db.close()
    }

    @Test
    fun migrate12To13_addsMoveOffset_andKeepsPoints() {
        helper.createDatabase(testDb, 12).apply {
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,modelYawDeg) " +
                    "VALUES ('c1','Pt',41.0,-76.0,10.0,555,'',-1,'INTERNAL',45.0)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(testDb, 13, true, MIGRATION_12_13)
        db.query("SELECT latitude, modelYawDeg, modelMoveEastM, modelMoveNorthM, modelMoveUpM FROM coordinates WHERE id='c1'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(41.0, c.getDouble(0), 0.0)        // the point is untouched
            assertEquals(45.0, c.getDouble(1), 0.0)        // existing placement kept
            assertTrue(c.isNull(2) && c.isNull(3) && c.isNull(4))   // not moved
        }
        db.close()
    }

    @Test
    fun migrate13To14_addsNullProvenance_andKeepsPoints() {
        helper.createDatabase(testDb, 13).apply {
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,altitudeMsl,crsEpsg,modelMoveUpM) " +
                    "VALUES ('c1','Pt',41.246813579246813,-76.0,187.12345678901234,555,'',-1,'EXTERNAL_TCP',219.5,6319,0.25)"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(testDb, 14, true, MIGRATION_13_14)
        db.query(
            "SELECT latitude, altitude, altitudeMsl, crsEpsg, modelMoveUpM, sourceFrame, receiverFrame, " +
                "coordinateEpoch, orthometricHeightSource, orthometricModel FROM coordinates WHERE id='c1'"
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(41.246813579246813, c.getDouble(0), 0.0)   // the point is untouched
            assertEquals(187.12345678901234, c.getDouble(1), 0.0)
            assertEquals(219.5, c.getDouble(2), 0.0)
            assertEquals(6319, c.getInt(3))
            assertEquals(0.25, c.getDouble(4), 0.0)
            for (i in 5..9) assertTrue(c.isNull(i))                  // unknown provenance, no back-fill
        }
        db.close()
    }

    @Test
    fun migrate17To18_freezesPlacement_andKeepsPoint() {
        helper.createDatabase(testDb, 17).apply {
            execSQL(
                "INSERT INTO models (id,name,fileName,filePath,fileSize,dateAdded,defaultScale,defaultYawDeg) " +
                    "VALUES ('m1','M','m.glb','/m.glb',1,0,1.5,10.0)"
            )
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,modelId," +
                    "modelScale,modelYawDeg,modelPitchDeg,modelRollDeg,modelPlacementOrigin,modelMoveEastM) " +
                    "VALUES ('p','Pt',41.0,-76.0,10.0,555,'',-1,'INTERNAL','m1',2.0,30.0,5.0,-8.0,'BOTTOM_CENTER',1.2)"
            )
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider) " +
                    "VALUES ('n','NoModel',42.0,-77.0,11.0,666,'ic_pin',-1,'INTERNAL')"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(testDb, 18, true, MIGRATION_17_18)
        // The model-linked placement is frozen into the canonical quaternion columns; the point is untouched.
        db.query(
            "SELECT latitude, modelScale, modelQuatW, modelAdjScale, modelAdjEusXM FROM coordinates WHERE id='p'"
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(41.0, c.getDouble(0), 0.0)            // survey position untouched
            assertEquals(2.0, c.getDouble(1), 0.0)             // legacy scalar retained this version
            assertTrue(!c.isNull(2) && !c.isNull(3) && !c.isNull(4))   // canonical placement written
        }
        // A coordinate with no model is left unset.
        db.query("SELECT modelQuatW, modelAdjScale FROM coordinates WHERE id='n'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0) && c.isNull(1))
        }
        db.close()
    }

    @Test
    fun migrate18To19_dropsScalarColumns_keepsCanonicalPlacementAndPoint() {
        // Seed a v18 database as it stands after the v17->v18 freeze: the scalar placement columns are
        // still present and the canonical columns are already written (the authority). v19 must drop the
        // seven scalar columns while keeping every surveyed value, the canonical placement byte-identical,
        // and the anchoring metadata (origin preset + offsets). The canonical columns here carry a combined
        // rotation, a non-unit scale and a non-zero EUS translation — the §11 placement cases.
        helper.createDatabase(testDb, 18).apply {
            execSQL(
                "INSERT INTO models (id,name,fileName,filePath,fileSize,dateAdded,defaultScale,defaultYawDeg) " +
                    "VALUES ('m1','M','m.glb','/m.glb',1,0,1.5,10.0)"
            )
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider,modelId," +
                    "modelScale,modelYawDeg,modelPitchDeg,modelRollDeg,modelVerticalOffsetM," +
                    "modelOriginOffsetXM,modelOriginOffsetYM,modelOriginOffsetZM,modelPlacementOrigin," +
                    "modelMoveEastM,modelMoveNorthM,modelMoveUpM," +
                    "modelQuatW,modelQuatX,modelQuatY,modelQuatZ,modelAdjScale,modelAdjEusXM,modelAdjEusYM,modelAdjEusZM) " +
                    "VALUES ('p','Pt',41.0,-76.0,10.0,555,'',-1,'INTERNAL','m1'," +
                    "2.0,30.0,5.0,-8.0,0.15,1.25,-0.5,3.0,'BOTTOM_CENTER',1.2,-0.7,0.3," +
                    "0.8923991008,0.0616284,0.4396797,0.0841786,2.0,1.2,0.3,0.7)"
            )
            // A row with no model keeps unset canonical columns.
            execSQL(
                "INSERT INTO coordinates (id,name,latitude,longitude,altitude,timestamp,icon,color,provider) " +
                    "VALUES ('n','NoModel',42.0,-77.0,11.0,666,'ic_pin',-1,'INTERNAL')"
            )
            close()
        }
        val db = helper.runMigrationsAndValidate(testDb, 19, true, MIGRATION_18_19)
        // Surveyed position, canonical placement and anchoring metadata all survive byte-for-byte.
        db.query(
            "SELECT latitude, altitude, modelQuatW, modelQuatZ, modelAdjScale, modelAdjEusXM, modelAdjEusZM, " +
                "modelVerticalOffsetM, modelOriginOffsetXM, modelPlacementOrigin FROM coordinates WHERE id='p'"
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(41.0, c.getDouble(0), 0.0)
            assertEquals(10.0, c.getDouble(1), 0.0)
            assertEquals(0.8923991008, c.getDouble(2), 0.0)
            assertEquals(0.0841786, c.getDouble(3), 0.0)
            assertEquals(2.0, c.getDouble(4), 0.0)
            assertEquals(1.2, c.getDouble(5), 0.0)
            assertEquals(0.7, c.getDouble(6), 0.0)
            assertEquals(0.15, c.getDouble(7), 0.0)
            assertEquals(1.25, c.getDouble(8), 0.0)
            assertEquals("BOTTOM_CENTER", c.getString(9))
        }
        db.query("SELECT modelQuatW, modelAdjScale FROM coordinates WHERE id='n'").use { c ->
            assertTrue(c.moveToFirst())
            assertTrue(c.isNull(0) && c.isNull(1))
        }
        // The seven superseded scalar placement columns are gone.
        db.query("PRAGMA table_info(coordinates)").use { c ->
            val names = mutableSetOf<String>()
            while (c.moveToNext()) names += c.getString(c.getColumnIndexOrThrow("name"))
            for (col in listOf("modelScale", "modelYawDeg", "modelPitchDeg", "modelRollDeg",
                "modelMoveEastM", "modelMoveNorthM", "modelMoveUpM")) {
                assertTrue("$col should be dropped by v19", col !in names)
            }
            // The anchoring and canonical columns remain.
            for (col in listOf("modelVerticalOffsetM", "modelOriginOffsetXM", "modelPlacementOrigin",
                "modelQuatW", "modelAdjScale", "modelAdjEusXM")) {
                assertTrue("$col should be retained", col in names)
            }
        }
        db.close()
    }

    @Test
    fun fullChain_3To10_isContiguous() {
        // The earliest exported schema is v3; it must upgrade all the way to v10 without a
        // destructive fallback (exercises the 3->4 and 6->7 no-op bridges).
        helper.createDatabase(testDb, 3).apply { close() }
        helper.runMigrationsAndValidate(
            testDb, 10, true,
            MIGRATION_3_4, Migration4To5(), MIGRATION_5_6,
            MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10
        ).close()
    }
}
