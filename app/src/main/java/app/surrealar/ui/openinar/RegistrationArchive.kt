package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.RegistrationComposition
import io.github.pennstatecs.geokit.models.spatial.MeshSnapping

import android.content.Context
import android.util.AtomicFile
import app.surrealar.data.local.entity.CoordinateEntity
import io.github.pennstatecs.geokit.ar.calibration.*
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.json.JSONArray
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Explicitly saved local archive; contains private survey coordinates. Never add to ordinary diagnostics. */
internal object RegistrationArchive {
    const val VERSION = 1
    /** Version of the additive `geometryAssessment` field (GeoKit ControlGeometryAssessment, translation + heading). */
    const val GEOMETRY_ASSESSMENT_VERSION = 1
    /** Identifies the registration calculation (translation and heading least squares, robust heading, acceptance
     * criteria, diagnostics). Increment when a change can alter archived solutions or diagnostics for the same inputs.
     * Additive archive field; archives without it predate this field. */
    const val REGISTRATION_ALGORITHM_VERSION = 1
    private const val MAX_BYTES = 8L*1024*1024
    internal data class CapturedPair(
        val pairing:ControlPointCorrespondenceManager.Pairing,
        val reference:CoordinateEntity,
        val epochGapDays:Double
    )
    internal data class CaptureInput(
        val anchor:CoordinateEntity,
        val modelId:String,
        val hash:String,
        val placement:ModelPlacement,
        val scale:Float,
        val result:RegistrationAssessment.Result,
        val pairs:List<CapturedPair>,
        val vertical:RegistrationVerticalAlignment.Result?=null
    )

    /** Main-thread boundary: copy mutable session membership into immutable archive inputs. */
    fun snapshot(anchor:CoordinateEntity,modelId:String,hash:String,controller:SurveyReferenceController,
        p:ModelPlacement,scale:Float,result:RegistrationAssessment.Result,
        vertical:RegistrationVerticalAlignment.Result?=null):CaptureInput {
        return CaptureInput(anchor.copy(),modelId,hash,p,scale,result,snapshotPairs(controller),vertical)
    }

    fun snapshotPairs(controller: SurveyReferenceController): List<CapturedPair> =
        java.util.Collections.unmodifiableList(controller.manager.snapshot().map { pairing ->
            val reference = requireNotNull(controller.reference(pairing.referenceId))
            CapturedPair(pairing, reference.copy(), controller.epochGapDays(reference))
        })

    fun sha256(file: File,checkpoint:()->Unit = {}): String {
        val length=file.length(); val modified=file.lastModified()
        require(file.isFile)
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf=ByteArray(128*1024)
            while(true){ checkpoint();val n=input.read(buf); if(n<0)break; digest.update(buf,0,n) }
        }
        require(file.length()==length && file.lastModified()==modified) { "Model changed while hashing" }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun point(e:Double,n:Double,u:Double)=JSONArray().put(e).put(n).put(u)
    internal fun provenance(c:CoordinateEntity)=JSONObject().apply {
        put("id",c.id);put("latitude",c.latitude);put("longitude",c.longitude);put("ellipsoidalHeightM",c.altitude)
        put("crs",c.crsEpsg ?: JSONObject.NULL);put("frame",c.sourceFrame ?: JSONObject.NULL)
        put("epoch",c.coordinateEpoch ?: JSONObject.NULL);put("receiverFrame",c.receiverFrame ?: JSONObject.NULL)
        put("provider",c.provider.name);put("captureMethod",c.captureMethod ?: JSONObject.NULL)
        put("antennaHeightM",c.antennaHeightM ?: JSONObject.NULL)
        put("hAccuracyM",c.horizontalAccuracyM ?: JSONObject.NULL);put("vAccuracyM",c.verticalAccuracyM ?: JSONObject.NULL)
        put("rtkStatus",c.rtkStatus?.name ?: JSONObject.NULL);put("timestamp",c.timestamp)
    }
    private fun placement(p:ModelPlacement)=JSONObject().apply {
        put("scale",p.scale.toDouble());put("yaw",p.yawDeg.toDouble());put("pitch",p.pitchDeg.toDouble());put("roll",p.rollDeg.toDouble())
        put("verticalOffsetM",p.verticalOffsetM.toDouble());put("origin",p.placementOrigin.name)
        put("originOffset",point(p.originOffsetXM.toDouble(),p.originOffsetYM.toDouble(),p.originOffsetZM.toDouble()))
        put("moveEnu",point(p.moveEastM.toDouble(),p.moveNorthM.toDouble(),p.moveUpM.toDouble()))
    }
    private fun report(r:ResidualReport?,checkpoint:()->Unit):Any = r?.let {
        JSONObject().put("horizontalRmsM",it.horizontalRmsM).put("verticalRmsM",it.verticalRmsM)
            .put("spatialRmsM",it.spatialRmsM).put("maxSpatialM",it.maxSpatialM)
            .put("points",JSONArray().apply { for(v in it.residuals) { checkpoint();put(JSONObject().put("id",v.id)
                .put("enu",point(v.delta.eastM,v.delta.northM,v.delta.upM)).put("spatialM",v.spatialM)) } })
    } ?: JSONObject.NULL
    private fun solution(f:CalibrationFit?,check:ResidualReport?,p:ModelPlacement,checkpoint:()->Unit):Any=f?.let {
        val t=it.transform;val d=RegistrationComposition.delta(p,t)
        JSONObject().put("headingClockwiseDeg",t.headingDeg)
            .put("translationEnu",point(t.translation.eastM,t.translation.northM,t.translation.upM))
            .put("rendererMoveEnu",point(d.eastM.toDouble(),d.northM.toDouble(),d.upM.toDouble()))
            .put("rendererYawDelta",d.yawDeg.toDouble()).put("fit",report(it.fitResiduals,checkpoint)).put("check",report(check,checkpoint))
    } ?: JSONObject.NULL
    fun capture(anchor:CoordinateEntity,modelId:String,hash:String,controller:SurveyReferenceController,
        p:ModelPlacement,scale:Float,result:RegistrationAssessment.Result):JSONObject =
        capture(snapshot(anchor,modelId,hash,controller,p,scale,result))

    /** Pure serialization; safe on a worker after [snapshot] has run on the owning thread. */
    fun capture(input:CaptureInput,checkpoint:()->Unit = {}):JSONObject = JSONObject().apply {
        val anchor=input.anchor
        val modelId=input.modelId
        val hash=input.hash
        val p=input.placement
        val scale=input.scale
        val result=input.result
        require(hash.matches(Regex("[0-9a-f]{64}")))
        put("version",VERSION);put("createdAtMs",System.currentTimeMillis());put("modelId",modelId)
        put("modelSha256",hash);put("anchor",provenance(anchor));put("frame","anchor ENU metres; ellipsoidal height")
        put("epochPolicy","static-site approximation <= 7 days; no propagation")
        put("status","calculated_not_applied");put("placement",placement(p));put("globalScale",scale.toDouble())
        put("appVersion",app.surrealar.BuildConfig.VERSION_NAME)
        // Additive: GeoKit is an included build of this repository, so the build revision identifies both.
        put("registrationAlgorithmVersion",REGISTRATION_ALGORITHM_VERSION)
        put("buildRevision",app.surrealar.util.BuildInfo.gitHashWithDirty)
        put("pairs", encodePairs(input.pairs, checkpoint))
        put("fitBefore",report(result.assessment.fitBefore,checkpoint));put("checkBefore",report(result.assessment.checkBefore,checkpoint))
        put("translation",solution(result.translation,result.assessment.translationCheck,p,checkpoint))
        put("heading",solution(result.heading,result.assessment.headingCheck,p,checkpoint))
        input.vertical?.let { v ->
            val d=RegistrationComposition.delta(p,v.transform)
            put("vertical",JSONObject().put("headingClockwiseDeg",0.0)
                .put("translationEnu",point(0.0,0.0,v.transform.translation.upM))
                .put("rendererMoveEnu",point(d.eastM.toDouble(),d.northM.toDouble(),d.upM.toDouble()))
                .put("rendererYawDelta",d.yawDeg.toDouble())
                .put("fit",report(v.fit,checkpoint)).put("check",report(v.check,checkpoint))
                .put("conditionalUpSigmaM",v.conditionalUpSigmaM ?: JSONObject.NULL)
                .put("failures",JSONArray(v.failures)))
        }
        put("headingUnavailable",result.headingUnavailable ?: JSONObject.NULL)
        fun geometry(g:ControlGeometry?):Any=g?.let { checkpoint();JSONObject().put("rmsRadiusM",it.rmsRadiusM)
            .put("majorSpreadM",it.majorSpreadM).put("minorSpreadM",it.minorSpreadM) } ?: JSONObject.NULL
        put("sourceGeometry",geometry(result.sourceGeometry));put("targetGeometry",geometry(result.targetGeometry))
        // Additive (archive VERSION unchanged): per-model pre-solve geometry; readers use optional access.
        checkpoint()
        put("geometryAssessmentVersion",GEOMETRY_ASSESSMENT_VERSION)
        put("geometryAssessment",RegistrationGeometryGuidance.json(result.geometry))
        put("minimumHeadingRadiusM",result.minimumHeadingRadiusM)
        put("horizontalScaleDiscrepancyPpm",result.horizontalScaleDiscrepancyPpm ?: JSONObject.NULL)
        put("scaleDisplacementAt100SourceM",result.scaleDisplacementM(100.0) ?: JSONObject.NULL)
        put("scaleDisplacementAt1000SourceM",result.scaleDisplacementM(1000.0) ?: JSONObject.NULL)
        result.assessment.warnings.forEach { checkpoint() }
        put("warnings",JSONArray(result.assessment.warnings))
        val q=result.quality
        val criteria=q.criteria
        put("quality",JSONObject().apply {
            put("criteria",JSONObject().put("maxFitRmsM",criteria.maxFitRmsM)
                .put("maxCheckRmsM",criteria.maxCheckRmsM).put("maxCheckPointM",criteria.maxCheckPointM)
                .put("minChecks",criteria.minChecks).put("maxHeadingSigmaDeg",criteria.maxHeadingSigmaDeg)
                .put("maxParameterSigmaM",criteria.maxParameterSigmaM).put("robustCutoffM",criteria.robustCutoffM)
                .put("enforce",criteria.enforce))
            put("assumptions","Relative weights; exact source features; independent isotropic target errors; excludes systematic error and AR drift")
            fun sigma(s:RegistrationQuality.Sigma)=point(s.east,s.north,s.up)
            fun details(s:RegistrationQuality.Solution?):Any=s?.let {
                JSONObject().put("failures",JSONArray(it.failures))
                    .put("heldOut",JSONArray().apply { for(h in it.heldOut){checkpoint();put(JSONObject()
                        .put("id",h.id).put("residualM",h.residualM ?: JSONObject.NULL)
                        .put("reason",h.reason ?: JSONObject.NULL))} })
                    .put("uncertainty",it.uncertainty?.let { u -> JSONObject()
                        .put("anchorSigmaEnu",sigma(u.anchor)).put("centroidSigmaEnu",sigma(u.centroid))
                        .put("headingSigmaDeg",u.headingDeg ?: JSONObject.NULL)
                        .put("centredCovariance",JSONArray(u.covariance.centredParameterCovariance().toList()))
                        .put("samples",JSONArray().apply { for(sample in u.samples){checkpoint()
                            put(JSONObject().put("id",sample.id).put("sigmaEnu",sigma(sample.sigma))) }})
                    } ?: JSONObject.NULL)
            } ?: JSONObject.NULL
            put("translation",details(q.translation));put("heading",details(q.heading))
            put("robustUnavailable",q.robustUnavailable ?: JSONObject.NULL)
            put("robust",q.robust?.let { robust -> JSONObject()
                .put("solution",solution(robust.fit,robust.check,p,checkpoint))
                .put("converged",robust.converged).put("iterations",robust.iterations)
                .put("multipliers",JSONObject().apply { robust.multipliers.forEach { (id,multiplier)->checkpoint();put(id,multiplier) } })
                .put("failures",JSONArray(robust.failures)) } ?: JSONObject.NULL)
        })
    }
    private fun encodePairs(pairs: List<CapturedPair>, checkpoint: () -> Unit = {}): JSONArray =
        JSONArray().apply {
            for(captured in pairs) {
                checkpoint()
                val pair=captured.pairing
                val ref=captured.reference
                put(JSONObject().put("reference",provenance(ref)).put("name",ref.name)
                    .put("local",point(pair.local.x,pair.local.y,pair.local.z))
                    .put("targetEnu",point(pair.target.eastM,pair.target.northM,pair.target.upM))
                    .put("role",pair.role.name).put("weight",pair.weight).put("snap",pair.snap.name)
                    .put("triangle",pair.triangleIndex).put("snapDisplacementM",pair.snapDisplacementM)
                    .put("epochGapDays",captured.epochGapDays))
            }
        }

    fun draft(anchor: CoordinateEntity, modelId: String, hash: String, pairs: List<CapturedPair>): JSONObject =
        JSONObject().put("version", VERSION).put("kind", "registration_draft")
            .put("modelId", modelId).put("modelSha256", hash)
            .put("anchor", provenance(anchor)).put("pairs", encodePairs(pairs))

    /** Validate every reference before publishing a new session. Recompute targets, never trust archived ENU. */
    // Compare values, not JSONObject serialization order. Require the exact recorded schema and
    // types; a numeric string must not masquerade as a survey coordinate or epoch.
    internal fun sameProvenance(saved:JSONObject,expected:JSONObject):Boolean {
        if(saved.keys().asSequence().toSet()!=expected.keys().asSequence().toSet()) return false
        return expected.keys().asSequence().all { key ->
            val a=saved.get(key);val b=expected.get(key)
            when {
                saved.isNull(key) || expected.isNull(key) -> saved.isNull(key) && expected.isNull(key)
                a is Number && b is Number -> java.math.BigDecimal(a.toString()).compareTo(java.math.BigDecimal(b.toString()))==0
                else -> a==b
            }
        }
    }

    /** Read-only provenance comparison for inventory; does not reconstruct a registration. */
    internal fun matchesProvenance(saved:JSONObject,current:CoordinateEntity):Boolean =
        sameProvenance(saved,provenance(current))

    fun validateIdentity(record:JSONObject,anchor:CoordinateEntity,modelId:String,hash:String) {
        require(record.getInt("version")==VERSION) { "Unsupported archive version" }
        require(record.getString("modelId")==modelId && record.getString("modelSha256")==hash) { "Model revision changed" }
        require(sameProvenance(record.getJSONObject("anchor"),provenance(anchor))) { "Anchor provenance changed" }
    }

    fun restore(record:JSONObject,anchor:CoordinateEntity,modelId:String,hash:String,revision:String,
        altitudeMode:String,points:List<CoordinateEntity>,checkpoint:()->Unit = {}):SurveyReferenceController {
        validateIdentity(record,anchor,modelId,hash)
        val pointById=HashMap<String,CoordinateEntity>(points.size)
        points.forEach { checkpoint();pointById.putIfAbsent(it.id,it) }
        val c=SurveyReferenceController(anchor,revision,altitudeMode)
        val pairs=record.getJSONArray("pairs");require(pairs.length() in 1..10000 ||
            (pairs.length()==0 && record.optString("kind")=="registration_draft" && record.has("sessionPlacement")))
        for(i in 0 until pairs.length()) {
            checkpoint()
            val row=pairs.getJSONObject(i);val saved=row.getJSONObject("reference")
            val ref=pointById[saved.getString("id")] ?: throw IllegalArgumentException("Reference deleted")
            require(sameProvenance(saved,provenance(ref))) { "Reference provenance changed" }
            val a=row.getJSONArray("local");val local=MeshPoint(a.getDouble(0),a.getDouble(1),a.getDouble(2))
            val weight=(row.get("weight") as? Number)?.toDouble()
            require(weight!=null && weight.isFinite() && weight>0.0) { "Invalid archived relative weight" }
            c.pair(MeshSnapping.Selection(local,local,row.getInt("triangle"),0.0,
                row.getDouble("snapDisplacementM"),MeshSnapping.Snap.valueOf(row.getString("snap"))),
                ref,ControlPointCorrespondenceManager.Role.valueOf(row.getString("role")),acknowledgeStaticEpoch=true,
                weight=weight)
        }
        return c
    }
    private fun file(context:Context,id:String):File {
        val key=RegistrationStorageInventory.ownerKey(id)
        return File(File(context.noBackupFilesDir,"registration_archives").apply{mkdirs()},"$key.json")
    }
    @Synchronized fun save(context:Context,id:String,record:JSONObject) {
        val bytes=record.toString(2).toByteArray(Charsets.UTF_8);require(bytes.size.toLong()<=MAX_BYTES)
        val target=file(context,id)
        RegistrationStorageBudget.write(context,target,bytes.size.toLong(),RegistrationStorageBudget.Write.ORDINARY) {
            val atomic=AtomicFile(target);val out=atomic.startWrite()
            try{out.write(bytes);atomic.finishWrite(out)}catch(e:Exception){atomic.failWrite(out);throw e}
        }
    }
    @Synchronized fun load(context:Context,id:String):JSONObject {
        val f=file(context,id);require(f.isFile && f.length() in 1..MAX_BYTES) { "No valid saved calibration" }
        // Strict, bounded, non-recursive parse: an archive is an external file that a deeply
        // nested or duplicate-keyed payload could otherwise turn into a StackOverflowError or
        // an ambiguous record. Rejections surface as IllegalArgumentException, like the rest.
        return BoundedJson.parseObject(AtomicFile(f).readFully().toString(Charsets.UTF_8),MAX_BYTES.toInt())
    }
    @Synchronized internal fun discardOrphan(context: Context, selected: RegistrationOrphanReview.Candidate): Boolean {
        require(selected.kind == RegistrationOrphanReview.Kind.ARCHIVE)
        return RegistrationOrphanReview.deleteUnchanged(context.noBackupFilesDir,selected)
    }

    /** Remove the local calibration snapshot only; history and survey data are independent. */
    @Synchronized fun discard(context: Context, id: String): Boolean {
        val target = file(context,id)
        fun exists() = target.exists() || File(target.path+".bak").exists() || File(target.path+".new").exists()
        if (!exists()) return false
        AtomicFile(target).delete()
        check(!exists()) { "Could not delete calibration archive" }
        return true
    }

    fun csv(record:JSONObject,checkpoint:()->Unit = {}):String=buildString {
        // Columns are only ever appended, so existing readers keep working.
        appendLine("reference_id,role,stage,east_m,north_m,up_m,spatial_m,relative_weight")
        val pairs=record.getJSONArray("pairs")
        val roles=HashMap<String,String>();val weights=HashMap<String,Double>()
        for(i in 0 until pairs.length()) {
            checkpoint()
            val p=pairs.getJSONObject(i);val id=p.getJSONObject("reference").getString("id")
            roles[id]=p.getString("role");p.optDouble("weight").takeIf { it.isFinite() }?.let { weights[id]=it }
        }
        fun quote(s:String):String {
            val safe=if(s.firstOrNull() in listOf('=','+','-','@','\t','\r')) "'$s" else s
            return "\""+safe.replace("\"","\"\"")+"\""
        }
        fun rows(stage:String,r:JSONObject?) {
            val a=r?.optJSONArray("points") ?: return
            for(i in 0 until a.length()) {
                checkpoint()
                val v=a.getJSONObject(i);val id=v.getString("id");val enu=v.getJSONArray("enu")
                appendLine(listOf(quote(id),quote(roles[id].orEmpty()),stage,enu.getDouble(0),enu.getDouble(1),enu.getDouble(2),v.getDouble("spatialM"),
                    weights[id]?.toString().orEmpty()).joinToString(","))
            }
        }
        rows("before_fit",record.optJSONObject("fitBefore"));rows("before_check",record.optJSONObject("checkBefore"))
        for(s in listOf("vertical","translation","heading")){val r=record.optJSONObject(s);rows(s+"_fit",r?.optJSONObject("fit"));rows(s+"_check",r?.optJSONObject("check"))}
        val robust=record.optJSONObject("quality")?.optJSONObject("robust")?.optJSONObject("solution")
        rows("robust_fit",robust?.optJSONObject("fit"));rows("robust_check",robust?.optJSONObject("check"))
    }
}
