package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class)
class RegistrationArchiveTest {
    @get:Rule val tmp=TemporaryFolder()
    private val anchor=CoordinateEntity(id="anchor",name="Anchor",latitude=40.0,longitude=-76.0,
        altitude=300.0,timestamp=1L,icon="pin",color=0,provider=Provider.EXTERNAL_TCP,
        captureMethod="external_gnss",horizontalAccuracyM=.02,verticalAccuracyM=.03,
        sourceFrame=FrameTokens.WGS84_AS_ITRF2014,coordinateEpoch=2026.5)
    private val reference=anchor.copy(id="ref",name="Reference",altitude=302.0)
    private val hash="a".repeat(64)
    private fun record():JSONObject {
        val controller=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        val local=MeshPoint(0.0,0.0,0.0)
        controller.pair(MeshSnapping.Selection(local,local,0,1.0,0.0,
            MeshSnapping.Snap.VERTEX),reference,ControlPointCorrespondenceManager.Role.FIT)
        val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val result=RegistrationCalculation.calculate(controller.manager,
            ModelCoordinateResolution("v1",controller.frameId,identity,controller.origin,controller.origin))
        return RegistrationArchive.capture(anchor,"model",hash,controller,ModelPlacement(),1f,result)
    }
    @Test fun roundTripRestoresControlsWithoutApplyingPlacement() {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val saved=record()
        RegistrationArchive.save(ctx,anchor.id,saved)
        val loaded=RegistrationArchive.load(ctx,anchor.id)
        val restored=RegistrationArchive.restore(loaded,anchor,"model",hash,"v2",AltitudePolicy.STORED,listOf(reference))
        assertEquals("calculated_not_applied",loaded.getString("status"))
        assertEquals("v2",restored.modelRevision)
        assertEquals(2.0,restored.manager.snapshot().single().target.upM,1e-6)
        assertTrue(RegistrationArchive.csv(loaded).contains("translation_fit"))
        assertTrue(RegistrationArchive.csv(loaded).contains("before_fit"))
    }
    @Test fun privateDraftRestoresRolesAndCanBeCleared() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val controller = SurveyReferenceController(anchor, "v1", AltitudePolicy.STORED)
        val local = MeshPoint(0.0, 0.0, 0.0)
        controller.pair(MeshSnapping.Selection(local, local, 0, 1.0, 0.0, MeshSnapping.Snap.VERTEX),
            reference, ControlPointCorrespondenceManager.Role.CHECK)
        RegistrationDraftStore.checkpoint(ctx, anchor, "model", hash, RegistrationArchive.snapshotPairs(controller))
        val draft = RegistrationDraftStore.load(ctx, anchor.id)
        assertFalse(draft.has("placement"))
        assertFalse(draft.has("translation"))
        val restored = RegistrationArchive.restore(draft, anchor, "model", hash, "v2",
            AltitudePolicy.STORED, listOf(reference))
        assertEquals(ControlPointCorrespondenceManager.Role.CHECK, restored.manager.snapshot().single().role)
        assertTrue(runCatching {
            RegistrationArchive.restore(draft, anchor, "model", "b".repeat(64), "v2",
                AltitudePolicy.STORED, listOf(reference))
        }.isFailure)
        RegistrationDraftStore.checkpoint(ctx, anchor, "model", hash, emptyList())
        assertTrue(runCatching { RegistrationDraftStore.load(ctx, anchor.id) }.isFailure)
    }

    @Test fun changedModelReferenceOrSchemaRejected() {
        val saved=record()
        fun reject(record:JSONObject=saved, fingerprint:String=hash,points:List<CoordinateEntity> = listOf(reference)) {
            try { RegistrationArchive.restore(record,anchor,"model",fingerprint,"v2",AltitudePolicy.STORED,points)
                fail("Expected archive rejection") } catch (_:IllegalArgumentException) {}
        }
        reject(fingerprint="b".repeat(64))
        reject(points=emptyList())
        reject(points=listOf(reference.copy(altitude=303.0)))
        reject(record=JSONObject(saved.toString()).put("version",99))
    }
    @Test fun captureSnapshotSurvivesLiveSessionMutation() {
        val controller=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        val local=MeshPoint(0.0,0.0,0.0)
        controller.pair(MeshSnapping.Selection(local,local,0,1.0,0.0,
            MeshSnapping.Snap.VERTEX),reference,ControlPointCorrespondenceManager.Role.FIT)
        val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val result=RegistrationCalculation.calculate(controller.manager,
            ModelCoordinateResolution("v1",controller.frameId,identity,controller.origin,controller.origin))
        val input=RegistrationArchive.snapshot(anchor,"model",hash,controller,ModelPlacement(),1f,result)
        controller.clear()
        assertEquals(1,input.pairs.size)
        assertEquals(1,RegistrationArchive.capture(input).getJSONArray("pairs").length())
        assertTrue(runCatching {
            (input.pairs as MutableList<RegistrationArchive.CapturedPair>).clear()
        }.isFailure)
        assertTrue(runCatching {
            RegistrationArchive.capture(input){throw kotlinx.coroutines.CancellationException("cancel serialization")}
        }.isFailure)
    }
    @Test fun modelFingerprintDetectsSameSizeContentChanges() {
        val file=tmp.newFile("model.glb");file.writeText("abc")
        val first=RegistrationArchive.sha256(file)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",first)
        val modified=file.lastModified();file.writeText("abd");file.setLastModified(modified)
        assertNotEquals(first,RegistrationArchive.sha256(file))
    }
}
