package app.surrealar.ui.openinar

import app.surrealar.domain.model.PlacementOperationId
import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import app.surrealar.data.local.entity.CoordinateEntity
import app.surrealar.domain.model.FrameTokens
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelMove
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
        val geometry=loaded.getJSONArray("geometryAssessment")
        assertEquals(RegistrationArchive.GEOMETRY_ASSESSMENT_VERSION,loaded.getInt("geometryAssessmentVersion"))
        assertEquals(listOf("TRANSLATION","HEADING"),(0 until geometry.length()).map { geometry.getJSONObject(it).getString("model") })
        assertEquals("UNSOLVABLE",geometry.getJSONObject(1).getString("classification"))
    }
    @Test fun privateDraftRestoresRolesAndCanBeCleared() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val controller = SurveyReferenceController(anchor, "v1", AltitudePolicy.STORED)
        val local = MeshPoint(0.0, 0.0, 0.0)
        controller.pair(MeshSnapping.Selection(local, local, 0, 1.0, 0.0, MeshSnapping.Snap.VERTEX),
            reference, ControlPointCorrespondenceManager.Role.CHECK)
        controller.changeWeight(reference.id,2.5)
        RegistrationDraftStore.checkpoint(ctx, anchor, "model", hash, RegistrationArchive.snapshotPairs(controller))
        val draft = RegistrationDraftStore.load(ctx, anchor.id)
        assertFalse(draft.has("placement"))
        assertFalse(draft.has("translation"))
        val restored = RegistrationArchive.restore(draft, anchor, "model", hash, "v2",
            AltitudePolicy.STORED, listOf(reference))
        assertEquals(ControlPointCorrespondenceManager.Role.CHECK, restored.manager.snapshot().single().role)
        assertEquals(2.5,restored.manager.snapshot().single().weight,0.0)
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
    @Test fun weightedMultiControlArchiveRoundTripIncludesHeadingRobustAndUncertainty() {
        val controller=SurveyReferenceController(anchor,"v1",AltitudePolicy.STORED)
        val references=listOf(
            reference.copy(id="a",longitude=anchor.longitude+.0001),
            reference.copy(id="b",latitude=anchor.latitude+.0001),
            reference.copy(id="c",longitude=anchor.longitude-.0001),
            reference.copy(id="=check",latitude=anchor.latitude-.0001))
        references.forEachIndexed { i,ref ->
            val enu=controller.origin.toEnu(ref.latitude,ref.longitude,ref.altitude)
            val local=MeshPoint(enu[0]-1.0,enu[2]-2.0,-enu[1]+3.0)
            controller.pair(MeshSnapping.Selection(local,local,i,1.0,0.0,MeshSnapping.Snap.VERTEX),
                ref,if(i==3)ControlPointCorrespondenceManager.Role.CHECK else ControlPointCorrespondenceManager.Role.FIT,
                weight=(i+1).toDouble())
        }
        val identity=floatArrayOf(1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f,0f,0f,0f,0f,1f)
        val result=RegistrationCalculation.calculate(controller.manager,
            ModelCoordinateResolution("v1",controller.frameId,identity,controller.origin,controller.origin))
        val saved=RegistrationArchive.capture(anchor,"model",hash,controller,ModelPlacement(),1f,result)
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        RegistrationArchive.save(ctx,anchor.id,saved)
        val loaded=RegistrationArchive.load(ctx,anchor.id)
        val restored=RegistrationArchive.restore(loaded,anchor,"model",hash,"v2",AltitudePolicy.STORED,references)
        assertEquals(controller.manager.snapshot(),restored.manager.snapshot())
        assertNotNull(loaded.getJSONObject("heading").getJSONObject("check"))
        val quality=loaded.getJSONObject("quality")
        assertNotNull(quality.getJSONObject("heading").getJSONObject("uncertainty"))
        assertNotNull(quality.getJSONObject("robust").getJSONObject("solution"))
        val csv=RegistrationArchive.csv(loaded)
        assertTrue(csv.contains("robust_check"))
        assertTrue(csv.contains("\"'=check\""))
    }

    @Test fun provenanceOrderDoesNotMatterButTypeAndValueDo() {
        val saved=record()
        val original=saved.getJSONObject("anchor")
        val reordered=JSONObject()
        original.keys().asSequence().toList().reversed().forEach { reordered.put(it,original.get(it)) }
        saved.put("anchor",reordered)
        assertEquals(1,RegistrationArchive.restore(saved,anchor,"model",hash,"v2",AltitudePolicy.STORED,listOf(reference))
            .manager.snapshot().size)
        reordered.put("latitude","40.0")
        assertTrue(runCatching { RegistrationArchive.restore(saved,anchor,"model",hash,"v2",AltitudePolicy.STORED,listOf(reference)) }.isFailure)
    }

    @Test fun invalidArchivedWeightsAreRejected() {
        for(weight in listOf<Any>(0.0,-1.0,"2.0",JSONObject.NULL)) {
            val saved=record()
            saved.getJSONArray("pairs").getJSONObject(0).put("weight",weight)
            assertTrue(runCatching { RegistrationArchive.restore(saved,anchor,"model",hash,"v2",AltitudePolicy.STORED,listOf(reference)) }.isFailure)
        }
    }

    @Test fun modelFingerprintDetectsSameSizeContentChanges() {
        val file=tmp.newFile("model.glb");file.writeText("abc")
        val first=RegistrationArchive.sha256(file)
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",first)
        val modified=file.lastModified();file.writeText("abd");file.setLastModified(modified)
        assertNotEquals(first,RegistrationArchive.sha256(file))
    }
    @Test fun privateDraftPersistsPlacementAndHistoryWithoutChangingArchiveSemantics() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="placement-draft",updatedAt=42L)
        val base=ModelPlacement(moveEastM=3f)
        val move=io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=.0123f)
        val undo=mutableListOf(io.github.pennstatecs.geokit.ar.model.ModelMove())
        val expected=RegistrationPlacementDraft.State(move,PrecisionMoveEditor.History(undo.toList(),emptyList()))
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,emptyList(),
            RegistrationDraftStore.PlacementCheckpoint(base,1f,expected.copy(
                history=PrecisionMoveEditor.History(undo,emptyList()))))
        undo.clear()
        val saved=RegistrationDraftStore.load(ctx,point.id)
        assertEquals(0,saved.getJSONArray("pairs").length())
        assertFalse(saved.has("placement"))
        assertEquals(expected,RegistrationPlacementDraft.decode(
            saved.getJSONObject("sessionPlacement"),base,42L,1f))
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,emptyList())
        assertTrue(runCatching { RegistrationDraftStore.load(ctx,point.id) }.isFailure)
    }
    @Test fun committedJournalRemovesQueuedPlacementAndPreservesControls() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="save-barrier",updatedAt=42L)
        val controller=SurveyReferenceController(point,"v1",AltitudePolicy.STORED)
        val local=MeshPoint(0.0,0.0,0.0)
        controller.pair(MeshSnapping.Selection(local,local,0,1.0,0.0,MeshSnapping.Snap.VERTEX),
            reference,ControlPointCorrespondenceManager.Role.CHECK)
        val pairs=RegistrationArchive.snapshotPairs(controller)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,pairs,
            RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state))
        val operation = java.util.UUID.randomUUID().toString()
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,pairs,
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),operation)
            assertTrue(runCatching { RegistrationDraftStore.load(ctx,point.id) }.isFailure)
            val saved = requireNotNull(RegistrationDraftStore.reconcileClaimedSave(ctx,point.id) {
                assertEquals(operation,it)
                true
            })
            assertFalse(saved.has("sessionPlacement"))
            assertFalse(saved.has("pendingSave"))
            assertEquals(1,saved.getJSONArray("pairs").length())
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        val saved = RegistrationDraftStore.load(ctx,point.id)
        assertFalse(saved.has("sessionPlacement"))
        assertEquals(1,saved.getJSONArray("pairs").length())
    }
    @Test fun interruptedJournalWithoutReceiptRetainsAdjustmentAndReleasesClaim() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="journal-failed",updatedAt=42L)
        val operation=java.util.UUID.randomUUID().toString()
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val placement=RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state)
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            assertFalse(RegistrationDraftStore.claimSave(point.id))
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),placement,operation)
            assertTrue(runCatching { RegistrationDraftStore.load(ctx,point.id) }.isFailure)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        // A newer checkpoint cannot discard the unresolved operation.
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,emptyList())
        val record=requireNotNull(RegistrationDraftStore.reconcileSave(ctx,point.id) {
            assertEquals(operation,it); false
        })
        assertFalse(record.has("pendingSave"))
        assertEquals(state,RegistrationPlacementDraft.decode(record.getJSONObject("sessionPlacement"),ModelPlacement(),42L,1f))
        assertFalse(RegistrationDraftStore.saveInProgress(point.id))
    }

    @Test fun committedReceiptRemovesPlacementButPreservesControls() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="journal-committed",updatedAt=42L)
        val controller=SurveyReferenceController(point,"v1",AltitudePolicy.STORED)
        val local=MeshPoint(0.0,0.0,0.0)
        controller.pair(MeshSnapping.Selection(local,local,0,1.0,0.0,MeshSnapping.Snap.VERTEX),
            reference,ControlPointCorrespondenceManager.Role.CHECK)
        val pairs=RegistrationArchive.snapshotPairs(controller)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(upM=2f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val op=java.util.UUID.randomUUID().toString()
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,pairs,
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),op)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        assertTrue(runCatching { RegistrationDraftStore.reconcileSave(ctx,point.id) { error("Database unavailable") } }.isFailure)
        assertFalse(RegistrationDraftStore.saveInProgress(point.id))
        assertTrue(runCatching { RegistrationDraftStore.load(ctx,point.id) }.isFailure)
        val record=requireNotNull(RegistrationDraftStore.reconcileSave(ctx,point.id) { assertEquals(op,it);true })
        assertFalse(record.has("pendingSave"))
        assertFalse(record.has("sessionPlacement"))
        assertEquals(1,record.getJSONArray("pairs").length())
    }
    @Test fun explicitDiscardRefusesUnresolvedSave() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val point = anchor.copy(id="explicit-discard",updatedAt=42L)
        val state = RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val operation = java.util.UUID.randomUUID().toString()
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),operation)
            assertTrue(runCatching { RegistrationDraftStore.discard(ctx,point.id) }.isFailure)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        assertTrue(runCatching { RegistrationDraftStore.discard(ctx,point.id) }.isFailure)
        val record = requireNotNull(RegistrationDraftStore.reconcileSave(ctx,point.id) {
            assertEquals(operation,it)
            false
        })
        assertTrue(record.has("sessionPlacement"))
        assertTrue(RegistrationDraftStore.discard(ctx,point.id))
        assertFalse(RegistrationDraftStore.discard(ctx,point.id))
    }

    @Test fun discardArchiveDoesNotDeleteDraft() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val point = anchor.copy(id="discard-archive")
        val state = RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        RegistrationArchive.save(ctx,point.id,RegistrationArchive.draft(point,"model",hash,emptyList()))
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,emptyList(),
            RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state))
        assertTrue(RegistrationArchive.discard(ctx,point.id))
        assertFalse(RegistrationArchive.discard(ctx,point.id))
        assertTrue(RegistrationDraftStore.load(ctx,point.id).has("sessionPlacement"))
        assertTrue(RegistrationDraftStore.discard(ctx,point.id))
    }

    @Test fun generationMismatchPreservesUnresolvedJournalWithoutReceiptLookup() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val point = anchor.copy(id="generation-mismatch",updatedAt=42L)
        val state = RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val generation = java.util.UUID.randomUUID().toString()
        val operation = PlacementOperationId.create(generation)
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),operation,generation)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        var lookedUp = false
        assertTrue(runCatching {
            RegistrationDraftStore.reconcileSave(ctx,point.id,{ "different" }) {
                lookedUp = true
                false
            }
        }.isFailure)
        assertFalse(lookedUp)
        val record = requireNotNull(RegistrationDraftStore.reconcileSave(ctx,point.id,{ generation }) {
            assertEquals(operation,it)
            false
        })
        assertEquals(generation,record.getString("databaseGeneration"))
        assertTrue(record.has("sessionPlacement"))
        assertTrue(RegistrationDraftStore.discard(ctx,point.id))
    }

    @Test fun legacyPlacementHasNoVerifiedDatabaseGeneration() {
        assertTrue(runCatching {
            RegistrationDraftStore.requireGeneration(org.json.JSONObject(),"current")
        }.isFailure)
    }

    @Test fun orphanReviewProtectsChangedOwnedAndPendingRecords() {
        val root=tmp.newFolder("orphan-review").canonicalFile
        val dir=java.io.File(root,"registration_drafts").apply { mkdirs() }
        fun write(id:String,pending:Boolean=false):java.io.File =
            java.io.File(dir,RegistrationStorageInventory.ownerKey(id)+".json").apply {
                val r=RegistrationArchive.draft(anchor.copy(id=id),"model",hash,emptyList())
                if(pending) r.put("pendingSave",java.util.UUID.randomUUID().toString())
                writeText(r.toString())
            }
        val file=write("orphan")
        write("owned")
        write("pending",true)
        val selected=RegistrationOrphanReview.list(root,setOf("owned")).single()
        assertEquals("orphan",selected.anchorId)
        file.appendText(" ")
        assertTrue(runCatching { RegistrationOrphanReview.deleteUnchanged(root,selected) }.isFailure)
        assertTrue(file.exists())
        val fresh=RegistrationOrphanReview.list(root,setOf("owned")).single()
        assertTrue(RegistrationOrphanReview.deleteUnchanged(root,fresh))
        assertEquals(2,dir.listFiles()!!.size)
    }

    @Test fun orphanReviewProtectsAtomicSidecars() {
        val root=tmp.newFolder("orphan-sidecar").canonicalFile
        val dir=java.io.File(root,"registration_drafts").apply { mkdirs() }
        val file=java.io.File(dir,RegistrationStorageInventory.ownerKey(anchor.id)+".json")
        file.writeText(RegistrationArchive.draft(anchor,"model",hash,emptyList()).toString())
        java.io.File(file.path+".bak").writeText("unverified")
        assertTrue(RegistrationOrphanReview.list(root,emptySet()).isEmpty())
    }

    @Test fun obsoleteJournalAbandonmentPreservesEvidenceAndNeverRestoresMove() { kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="obsolete-journal-test",updatedAt=42L)
        val old=java.util.UUID.randomUUID().toString()
        val current=java.util.UUID.randomUUID().toString()
        val op=PlacementOperationId.create(old)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),op,old)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        assertTrue(RegistrationDraftStore.obsoleteJournals(ctx,old).none { it.anchorId==point.id })
        val selected=RegistrationDraftStore.obsoleteJournals(ctx,current).single { it.anchorId==point.id }
        assertTrue(RegistrationDraftStore.abandonObsolete(ctx,selected,{current}) {
            assertEquals(op,it);false
        })
        val remaining=RegistrationDraftStore.load(ctx,point.id)
        assertFalse(remaining.has("pendingSave"))
        assertFalse(remaining.has("sessionPlacement"))
        val evidence=java.io.File(ctx.noBackupFilesDir,"registration_abandoned/$op.json")
        assertTrue(evidence.isFile)
        assertEquals(op,JSONObject(evidence.readText()).getString("pendingSave"))
        RegistrationDraftStore.withProtectedOperations(ctx) { assertTrue(op in it) }
        assertTrue(RegistrationDraftStore.discard(ctx,point.id))
        evidence.delete()
    } }

    @Test fun revisionAuditDetectsSameIdModelReplacementAndReferenceChanges() = kotlinx.coroutines.runBlocking {
        val root=tmp.newFolder("revision-audit").canonicalFile
        val modelFile=java.io.File(root,"model.glb").apply { writeText("original model bytes") }
        val model=app.surrealar.data.local.entity.ModelEntity("model","Model","model.glb",
            modelFile.absolutePath,modelFile.length(),1L)
        val linked=anchor.copy(modelId="model")
        val saved=record().put("modelSha256",RegistrationArchive.sha256(modelFile))
        val dir=java.io.File(root,"registration_archives").apply { mkdirs() }
        java.io.File(dir,RegistrationStorageInventory.ownerKey(anchor.id)+".json").writeText(saved.toString())
        suspend fun findings(points:List<CoordinateEntity>) =
            RegistrationRevisionAudit.scan(root,points,listOf(model),null).counts
        assertEquals(1,findings(listOf(linked,reference))[RegistrationRevisionAudit.Finding.CURRENT])
        assertEquals(1,findings(listOf(linked))[RegistrationRevisionAudit.Finding.MISSING_REFERENCE])
        assertEquals(1,findings(listOf(linked,reference.copy(altitude=303.0)))[RegistrationRevisionAudit.Finding.CHANGED_REFERENCE])
        assertEquals(1,findings(listOf(linked.copy(latitude=41.0),reference))[RegistrationRevisionAudit.Finding.CHANGED_ANCHOR])
        modelFile.writeText("replacement model bytes")
        assertEquals(1,findings(listOf(linked,reference))[RegistrationRevisionAudit.Finding.CHANGED_MODEL_BYTES])
    }

    @Test fun provenanceImpactSeparatesMetadataFromPositionAndPlacementChanges() {
        val saved=record()
        val refs=mapOf(reference.id to reference)
        fun of(a:CoordinateEntity=anchor,points:Map<String,CoordinateEntity> = refs,p:ModelPlacement=ModelPlacement()) =
            RegistrationRevisionAudit.impactOf(saved,a,p,points)
        assertEquals(RegistrationProvenanceImpact.Impact.NONE,of())
        assertEquals(RegistrationProvenanceImpact.Impact.METADATA_ONLY,of(anchor.copy(timestamp=anchor.timestamp+1000)))
        assertEquals(RegistrationProvenanceImpact.Impact.METADATA_ONLY,
            of(points=mapOf(reference.id to reference.copy(horizontalAccuracyM=0.5))))
        assertEquals(RegistrationProvenanceImpact.Impact.RECALCULATE,of(anchor.copy(latitude=40.0001)))
        assertEquals(RegistrationProvenanceImpact.Impact.RECALCULATE,of(p=ModelPlacement(yawDeg=5f)))
        assertEquals(RegistrationProvenanceImpact.Impact.RECONFIRM_CONTROLS,
            of(points=mapOf(reference.id to reference.copy(altitude=303.0))))
        assertEquals(RegistrationProvenanceImpact.Impact.RECONFIRM_CONTROLS,of(points=emptyMap()))
        // The worst impact wins: a moved control outranks a moved anchor.
        assertEquals(RegistrationProvenanceImpact.Impact.RECONFIRM_CONTROLS,
            of(anchor.copy(latitude=40.0001),mapOf(reference.id to reference.copy(longitude=-76.0001))))
        assertEquals(setOf(RegistrationProvenanceImpact.Field.EPOCH,RegistrationProvenanceImpact.Field.ACCURACY_METADATA),
            RegistrationProvenanceImpact.changedFields(RegistrationArchive.provenance(anchor),
                RegistrationArchive.provenance(anchor.copy(coordinateEpoch=2025.5,verticalAccuracyM=0.02))))
    }

    @Test fun revisionAuditReportsImpactWithoutChangingFindings() = kotlinx.coroutines.runBlocking {
        val root=tmp.newFolder("revision-impact").canonicalFile
        val modelFile=java.io.File(root,"model.glb").apply { writeText("model bytes") }
        val model=app.surrealar.data.local.entity.ModelEntity("model","Model","model.glb",
            modelFile.absolutePath,modelFile.length(),1L)
        val linked=anchor.copy(modelId="model")
        val saved=record().put("modelSha256",RegistrationArchive.sha256(modelFile))
        val dir=java.io.File(root,"registration_archives").apply { mkdirs() }
        val file=java.io.File(dir,RegistrationStorageInventory.ownerKey(anchor.id)+".json")
        // Record the placement the database currently resolves to, so only the intended change differs.
        val placement=ModelPlacement.resolve(linked,model)
        saved.getJSONObject("placement").put("scale",placement.scale.toDouble()).put("yaw",placement.yawDeg.toDouble())
            .put("pitch",placement.pitchDeg.toDouble()).put("roll",placement.rollDeg.toDouble())
            .put("verticalOffsetM",placement.verticalOffsetM.toDouble()).put("origin",placement.placementOrigin.name)
            .put("originOffset",org.json.JSONArray().put(placement.originOffsetXM.toDouble())
                .put(placement.originOffsetYM.toDouble()).put(placement.originOffsetZM.toDouble()))
            .put("moveEnu",org.json.JSONArray().put(placement.moveEastM.toDouble())
                .put(placement.moveNorthM.toDouble()).put(placement.moveUpM.toDouble()))
        file.writeText(saved.toString())
        suspend fun scan(points:List<CoordinateEntity>) = RegistrationRevisionAudit.scan(root,points,listOf(model),null)
        val current=scan(listOf(linked,reference))
        assertEquals(1,current.counts[RegistrationRevisionAudit.Finding.CURRENT])
        assertEquals(1,current.impacts[RegistrationProvenanceImpact.Impact.NONE])
        val metadata=scan(listOf(linked.copy(timestamp=linked.timestamp+1),reference))
        assertEquals(1,metadata.counts[RegistrationRevisionAudit.Finding.CHANGED_ANCHOR])
        assertEquals(1,metadata.impacts[RegistrationProvenanceImpact.Impact.METADATA_ONLY])
        assertTrue(metadata.format().contains("metadata only: 1"))
        assertTrue(metadata.format().contains("restore still requires matching provenance"))
        val movedK=CanonicalPlacement.IDENTITY.applyMove(ModelMove(eastM=2f)).toColumns()
        val moved=scan(listOf(linked.copy(
            modelQuatW=movedK.quatW,modelQuatX=movedK.quatX,modelQuatY=movedK.quatY,modelQuatZ=movedK.quatZ,
            modelAdjScale=movedK.scale,modelAdjEusXM=movedK.eastUpSouthXM,
            modelAdjEusYM=movedK.eastUpSouthYM,modelAdjEusZM=movedK.eastUpSouthZM),reference))
        assertEquals(1,moved.counts[RegistrationRevisionAudit.Finding.CURRENT])
        assertEquals(1,moved.impacts[RegistrationProvenanceImpact.Impact.RECALCULATE])
        modelFile.writeText("replaced bytes")
        assertEquals(1,scan(listOf(linked,reference)).impacts[RegistrationProvenanceImpact.Impact.NOT_APPLICABLE])
    }

    @Test fun revisionAuditReportsAmbiguousSidecarsWithoutRepairingThem() = kotlinx.coroutines.runBlocking {
        val root=tmp.newFolder("revision-sidecar").canonicalFile
        val dir=java.io.File(root,"registration_drafts").apply { mkdirs() }
        val file=java.io.File(dir,RegistrationStorageInventory.ownerKey(anchor.id)+".json")
        val payload=RegistrationArchive.draft(anchor,"model",hash,emptyList()).toString()
        file.writeText(payload)
        val sidecar=java.io.File(file.path+".new").apply { writeText("incomplete") }
        val report=RegistrationRevisionAudit.scan(root,listOf(anchor),emptyList(),null)
        assertEquals(1,report.counts[RegistrationRevisionAudit.Finding.UNVERIFIED])
        assertEquals(payload,file.readText())
        assertEquals("incomplete",sidecar.readText())
    }

    @Test fun obsoleteJournalLookupFailureAndGenerationChangeLeaveOriginalIntact() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="obsolete-failure",updatedAt=42L)
        val old=java.util.UUID.randomUUID().toString()
        val current=java.util.UUID.randomUUID().toString()
        val op=PlacementOperationId.create(old)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),op,old)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        val file=java.io.File(ctx.noBackupFilesDir,"registration_drafts/"+RegistrationStorageInventory.ownerKey(point.id)+".json")
        val original=file.readBytes()
        val selected=RegistrationDraftStore.obsoleteJournals(ctx,current).single { it.anchorId==point.id }
        try {
            assertTrue(runCatching {
                RegistrationDraftStore.abandonObsolete(ctx,selected,{current}) { error("Receipt unavailable") }
            }.isFailure)
            assertArrayEquals(original,file.readBytes())
            var generation=current
            assertTrue(runCatching {
                RegistrationDraftStore.abandonObsolete(ctx,selected,{generation}) {
                    generation=java.util.UUID.randomUUID().toString()
                    false
                }
            }.isFailure)
            assertArrayEquals(original,file.readBytes())
            assertFalse(RegistrationDraftStore.saveInProgress(point.id))
            assertFalse(java.io.File(ctx.noBackupFilesDir,"registration_abandoned/$op.json").exists())
        } finally {
            RegistrationDraftStore.reconcileSave(ctx,point.id,{old}) { false }
            RegistrationDraftStore.discard(ctx,point.id)
        }
    }

    @Test fun checkpointWarningPersistsUntilPendingJournalIsResolved() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="checkpoint-warning",updatedAt=42L)
        val generation=java.util.UUID.randomUUID().toString()
        val op=PlacementOperationId.create(generation)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val placement=RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state)
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),placement,op,generation)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        try {
            RegistrationDraftStore.checkpoint(ctx,point,"model",hash,emptyList(),placement,generation)
            kotlinx.coroutines.withTimeout(5000) {
                while(RegistrationDraftStore.checkpointFailures.value[point.id]!=RegistrationDraftStore.CheckpointFailure.PENDING_JOURNAL)
                    kotlinx.coroutines.delay(10)
            }
            RegistrationDraftStore.reconcileSave(ctx,point.id,{generation}) { false }
            assertFalse(point.id in RegistrationDraftStore.checkpointFailures.value)
        } finally { RegistrationDraftStore.discard(ctx,point.id) }
    }

    /** Fills the configured logical budget (counted stores) with a single large file, so the next
     * ordinary/journal write is denied on budget while physical space stays ample. Returns the file. */
    private fun fillLogicalBudget(ctx:android.app.Application,mib:Int):java.io.File {
        val dir=java.io.File(ctx.noBackupFilesDir,"registration_archives").apply { mkdirs() }
        val filler=java.io.File(dir,"budget-filler.bin")
        java.io.RandomAccessFile(filler,"rw").use { it.setLength(mib.toLong()*1024*1024) }
        return filler
    }

    @Test fun journalPreparationStorageFailureKeepsDurableDraftAndRetrySucceeds() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="o1-storage",updatedAt=42L)
        val controller=SurveyReferenceController(point,"v1",AltitudePolicy.STORED)
        val local=MeshPoint(0.0,0.0,0.0)
        controller.pair(MeshSnapping.Selection(local,local,0,1.0,0.0,MeshSnapping.Snap.VERTEX),
            reference,ControlPointCorrespondenceManager.Role.CHECK)
        val pairs=RegistrationArchive.snapshotPairs(controller)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val placement=RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state)
        // A durable ordinary checkpoint with control pairs: the recoverable evidence that must survive.
        RegistrationDraftStore.checkpoint(ctx,point,"model",hash,pairs)
        assertEquals(1,RegistrationDraftStore.load(ctx,point.id).getJSONArray("pairs").length())
        RegistrationStorageBudget.setLimitMiB(ctx.applicationContext,128)
        val filler=fillLogicalBudget(ctx,130)
        val op=java.util.UUID.randomUUID().toString()
        try {
            assertTrue(RegistrationDraftStore.claimSave(point.id))
            try {
                assertTrue(runCatching {
                    RegistrationDraftStore.prepareSave(ctx,point,"model",hash,pairs,placement,op)
                }.isFailure)
            } finally { RegistrationDraftStore.releaseSave(point.id) }
            // Operator is notified the edits are session-only, not durably journalled.
            assertEquals(RegistrationDraftStore.CheckpointFailure.STORAGE_LIMIT,
                RegistrationDraftStore.checkpointFailures.value[point.id])
            // The earlier durable draft is intact and carries no unresolved transaction, so no unsafe
            // database placement can follow; the pending control pairs were not lost.
            filler.delete()
            val recovered=RegistrationDraftStore.load(ctx,point.id)
            assertFalse(recovered.has("pendingSave"))
            assertEquals(1,recovered.getJSONArray("pairs").length())
            // A subsequent retry, with budget restored, prepares and reconciles the journal cleanly.
            assertTrue(RegistrationDraftStore.claimSave(point.id))
            try {
                RegistrationDraftStore.prepareSave(ctx,point,"model",hash,pairs,placement,op)
            } finally { RegistrationDraftStore.releaseSave(point.id) }
            val saved=requireNotNull(RegistrationDraftStore.reconcileSave(ctx,point.id) { assertEquals(op,it);true })
            assertFalse(saved.has("pendingSave"))
            assertFalse(point.id in RegistrationDraftStore.checkpointFailures.value)
        } finally {
            filler.delete()
            RegistrationStorageBudget.setLimitMiB(ctx.applicationContext,256)
            RegistrationDraftStore.discard(ctx,point.id)
        }
    }

    @Test fun journalPreparationFilesystemFailureIsReportedAndWritesNoJournal() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="o1-filesystem",updatedAt=42L)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        val placement=RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state)
        val op=java.util.UUID.randomUUID().toString()
        // Obstruct the draft path with a directory so journal preparation hits a filesystem error.
        val keyFile=java.io.File(ctx.noBackupFilesDir,
            "registration_drafts/"+RegistrationStorageInventory.ownerKey(point.id)+".json")
        keyFile.parentFile!!.mkdirs()
        assertTrue(keyFile.mkdir())
        try {
            assertTrue(RegistrationDraftStore.claimSave(point.id))
            try {
                assertTrue(runCatching {
                    RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),placement,op)
                }.isFailure)
            } finally { RegistrationDraftStore.releaseSave(point.id) }
            assertEquals(RegistrationDraftStore.CheckpointFailure.WRITE_FAILED,
                RegistrationDraftStore.checkpointFailures.value[point.id])
            // No journal was written (the obstruction is still an empty directory) and the lease is free.
            assertEquals(0,(keyFile.listFiles()?.size ?: 0))
            assertFalse(RegistrationDraftStore.saveInProgress(point.id))
        } finally {
            keyFile.delete()
        }
        // With the obstruction gone a retry prepares the journal (and clears the warning on success).
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),placement,op)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        RegistrationDraftStore.reconcileSave(ctx,point.id) { false }
        RegistrationDraftStore.discard(ctx,point.id)
        Unit
    }

    @Test fun obsoleteJournalResolvesEvenWhenLogicalBudgetIsExhausted() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="o2-full-budget",updatedAt=42L)
        val old=java.util.UUID.randomUUID().toString()
        val current=java.util.UUID.randomUUID().toString()
        val op=PlacementOperationId.create(old)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),op,old)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        RegistrationStorageBudget.setLimitMiB(ctx.applicationContext,128)
        val filler=fillLogicalBudget(ctx,130)
        try {
            val selected=RegistrationDraftStore.obsoleteJournals(ctx,current).single { it.anchorId==point.id }
            // Resolution succeeds despite the logical budget being exhausted (physical space is ample).
            assertTrue(RegistrationDraftStore.abandonObsolete(ctx,selected,{current}) { assertEquals(op,it);false })
            val evidence=java.io.File(ctx.noBackupFilesDir,"registration_abandoned/$op.json")
            assertTrue(evidence.isFile)
            val remaining=RegistrationDraftStore.load(ctx,point.id)
            assertFalse(remaining.has("pendingSave"))
            assertFalse(remaining.has("sessionPlacement"))
            // The abandoned operation stays protected from receipt retirement.
            RegistrationDraftStore.withProtectedOperations(ctx) { assertTrue(op in it) }
            evidence.delete()
            Unit
        } finally {
            filler.delete()
            RegistrationStorageBudget.setLimitMiB(ctx.applicationContext,256)
            RegistrationDraftStore.discard(ctx,point.id)
        }
    }

    @Test fun identicalAbandonedEvidenceIsReusedAndConflictingEvidenceAborts() = kotlinx.coroutines.runBlocking {
        val ctx=ApplicationProvider.getApplicationContext<Application>()
        val point=anchor.copy(id="o2-evidence",updatedAt=42L)
        val old=java.util.UUID.randomUUID().toString()
        val current=java.util.UUID.randomUUID().toString()
        val op=PlacementOperationId.create(old)
        val state=RegistrationPlacementDraft.State(io.github.pennstatecs.geokit.ar.model.ModelMove(eastM=1f),
            PrecisionMoveEditor.History(emptyList(),emptyList()))
        assertTrue(RegistrationDraftStore.claimSave(point.id))
        try {
            RegistrationDraftStore.prepareSave(ctx,point,"model",hash,emptyList(),
                RegistrationDraftStore.PlacementCheckpoint(ModelPlacement(),1f,state),op,old)
        } finally { RegistrationDraftStore.releaseSave(point.id) }
        val journalFile=java.io.File(ctx.noBackupFilesDir,
            "registration_drafts/"+RegistrationStorageInventory.ownerKey(point.id)+".json")
        val evidence=java.io.File(ctx.noBackupFilesDir,"registration_abandoned/$op.json").apply { parentFile!!.mkdirs() }
        try {
            // A conflicting pre-existing evidence file aborts without touching the active journal.
            val original=journalFile.readBytes()
            evidence.writeText("not the original journal")
            val selected=RegistrationDraftStore.obsoleteJournals(ctx,current).single { it.anchorId==point.id }
            assertTrue(runCatching { RegistrationDraftStore.abandonObsolete(ctx,selected,{current}) { false } }.isFailure)
            assertArrayEquals(original,journalFile.readBytes())
            assertEquals("not the original journal",evidence.readText())
            // An identical verified evidence file is reused rather than rewritten.
            evidence.writeBytes(original)
            assertTrue(RegistrationDraftStore.abandonObsolete(ctx,selected,{current}) { false })
            assertArrayEquals(original,evidence.readBytes())
            assertFalse(RegistrationDraftStore.load(ctx,point.id).has("pendingSave"))
        } finally {
            evidence.delete()
            RegistrationDraftStore.discard(ctx,point.id)
        }
    }

}
