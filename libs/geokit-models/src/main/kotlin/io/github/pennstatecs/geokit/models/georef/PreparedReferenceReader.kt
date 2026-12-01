package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.models.glb.BoundedJson
import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.status.ProductStatus
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/** How a prepared model's geometry was produced (`operation` in the provenance). */
public enum class PreparationOperation(public val token:String) {
    /** Schema version 1: vertices mapped into local ENU in the declared frame. */
    SAME_FRAME_VERTEX_REPROJECTION("same-frame-vertex-reprojection"),
    /** Schema version 2: vertices transformed to a target frame at the same coordinate epoch, then to local ENU. */
    CROSS_FRAME_VERTEX_REPROJECTION("cross-frame-vertex-reprojection"),
}

/**
 * Explicit-preparation provenance recovered from a prepared GLB (`asset.extras.geokitPreparedReference`).
 *
 * **Structurally validated, not verified.** Every field was type-checked and checked for internal consistency, but
 * embedded metadata is not cryptographic proof: nothing here shows that the geometry in the file was actually
 * produced from the recorded source, or is geographically accurate. [transformationStatus] is the registry status
 * recorded at preparation time; [matchesCurrentRegistry] re-checks the recorded transformation against this
 * library's current registry, which is the strongest check available without the source file.
 *
 * Fields that a schema version does not record are null (never a guessed default): version 1 (same-frame) has no
 * transformation, status or dataset versions, and its target origin is the declared source origin.
 */
public class PreparedModelReference internal constructor(
    /** Provenance schema version: 1 (same-frame) or 2 (cross-frame). */
    public val schemaVersion:Int,
    public val operation:PreparationOperation,
    /** The original source declaration (coordinate reference, source origin, axes, geoid). */
    public val metadata:ModelGeoreferenceMetadata,
    /** SHA-256 of the source bytes the preparation was run on. */
    public val sourceSha256:String,
    public val maxRadiusM:Double,
    public val maxRoundingM:Double,
    /** The local ENU origin of the prepared geometry: frame and epoch of the PREPARED model. */
    public val targetOrigin:ModelEnuOrigin,
    /** Always false for explicit preparation (the reference was declared, not assumed). */
    public val referenceAssumed:Boolean,
    /** Version 2 only: description of the frame transformation applied. */
    public val transformationDescription:String?,
    /** Version 2 only: registry status of that transformation when the file was prepared. */
    public val transformationStatus:ProductStatus?,
    /** Version 2 only, when recorded: dataset versions used by the transformation. */
    public val transformationDatasetVersions:List<String>?,
) {
    public val sourceReference:ModelCoordinateReference get() = metadata.reference
    public val sourceOrigin:ModelEnuOrigin get() = metadata.origin
    public val sourceFrameId:String get() = metadata.origin.frameId
    public val targetFrameId:String get() = targetOrigin.frameId
    /** The coordinate epoch of both source and prepared geometry (no epoch propagation is ever applied). */
    public val epochYear:Double? get() = targetOrigin.epochYear
    public val sourceAxes:String get() = metadata.sourceAxes
    public val outputAxes:String get() = metadata.outputAxes
    public val heightReference:ModelHeightReference get() = metadata.reference.heightReference
    public val verticalDatum:String? get() = metadata.reference.verticalDatum
    public val geoidModelId:String? get() = metadata.geoidModelId
    public val geoidDataVersion:String? get() = metadata.geoidDataVersion

    /**
     * Whether this prepared model can be placed by a caller working in [frameId] at [epochYear], using the PREPARED
     * target frame and epoch (not the original source origin).
     *
     * True only when: both frames are known; they are the same frame, or the one explicitly supported labelling alias
     * pair `wgs84-as-itrf2014` ⇄ `itrf2014` (identical ITRF2014 coordinate numbers; [ReferenceFrame.coordinatesFrame]);
     * both epochs are known, finite and equal; and the output axes are `WEST_UP_NORTH` (the renderer convention).
     * There is no other alias: plain `wgs84` (the realisation-unspecified ensemble) is never equivalent to an ITRF
     * frame, and no coordinate epoch is propagated. An unknown epoch on either side is not evidence of compatibility.
     */
    public fun placementCompatible(frameId:String,epochYear:Double?):Boolean {
        val requested=ReferenceFrame.fromId(frameId)?:return false
        val prepared=ReferenceFrame.fromId(targetOrigin.frameId)?:return false
        val sameFrame=requested==prepared||(requested.coordinatesFrame==prepared.coordinatesFrame&&
            ReferenceFrame.WGS84_AS_ITRF2014 in setOf(requested,prepared))
        val e=targetOrigin.epochYear
        return sameFrame&&epochYear!=null&&epochYear.isFinite()&&e!=null&&e==epochYear&&metadata.outputAxes=="WEST_UP_NORTH"
    }

    /**
     * Version 2: true when this library's default (established) registry still offers the recorded transformation
     * between the recorded frames at the recorded epoch, with the same description, VERIFIED_LEGACY status and
     * dataset versions. Version 1 (no transformation): true. A re-check of the recorded claim, not of the geometry.
     */
    public fun matchesCurrentRegistry():Boolean {
        if(schemaVersion==1)return true
        val epoch=targetOrigin.epochYear?:return false
        val lookup=FrameTransformationRegistry.DEFAULT.find(sourceFrameId,targetFrameId,CoordinateEpoch(epoch))
        return lookup is FrameTransformationLookup.Available&&lookup.status==ProductStatus.VERIFIED_LEGACY&&
            lookup.transformation.description==transformationDescription&&
            (transformationDatasetVersions==null||lookup.transformation.datasetVersions==transformationDatasetVersions)
    }
}

/**
 * Recovers explicit-preparation provenance from a prepared GLB's `asset.extras.geokitPreparedReference`
 * block as a [PreparedModelReference], reading only the bounded JSON chunk — never the geometry.
 * Every field is structurally validated for type and internal consistency (version, operation, source
 * fingerprint, tolerances, matching source/target epochs, transformation status); this confirms the
 * recorded claim is well-formed, not that the geometry was produced from the recorded source. A
 * conflicting source declaration or legacy reprojection marker, or any malformed or inconsistent
 * metadata, throws [IllegalArgumentException]; a file without the prepared marker returns null.
 */
public object PreparedReferenceReader {
    private val V1_KEYS=setOf("version","sourceSha256","declaration","operation","maxRadiusM","maxRoundingM","referenceAssumed")
    private val V2_KEYS=V1_KEYS+setOf("targetOrigin","transformation","status","datasetVersions")
    private val ORIGIN_KEYS=setOf("latitudeDeg","longitudeDeg","ellipsoidalHeightM","frameId","epochYear")

    /**
     * Null only when the prepared marker is absent. Invalid, inconsistent, unknown-version or conflicting metadata
     * (including a GLB too short or malformed to read) throws [IllegalArgumentException]; other I/O failures throw
     * [java.io.IOException]. Reads only the bounded JSON chunk (BoundedJson), not the geometry.
     */
    public fun read(file:File):PreparedModelReference?=try {
        RandomAccessFile(file,"r").use{input->
            val h=GlbContainer.readHead(input);h.require(GlbContainer.HEAD_BYTES)
            require(h.magic==GlbContainer.MAGIC&&h.version==GlbContainer.VERSION_2&&
                GlbContainer.unsigned(h.declaredLength)==input.length()&&h.firstChunkType==GlbContainer.CHUNK_JSON){"Not a valid GLB"}
            require(h.firstChunkLength in 1..GlbGeoreferenceDetector.MAX_JSON_BYTES&&h.firstChunkLength%4==0&&
                20L+h.firstChunkLength<=input.length()){"Invalid GLB JSON chunk"}
            val data=ByteArray(h.firstChunkLength);input.readFully(data)
            val asset=BoundedJson.parseObject(String(data,Charsets.UTF_8),GlbGeoreferenceDetector.MAX_JSON_BYTES).opt("asset")
            val extras=(asset as? JSONObject)?.opt("extras") as? JSONObject
            if(extras==null||!extras.has(ExplicitGlbPreparation.PREPARED_KEY))return@use null
            require(!extras.has(ModelDeclarationReader.EMBEDDED_KEY)&&!extras.has(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY)){
                "Conflicting declaration or legacy marker"}
            parse(extras.get(ExplicitGlbPreparation.PREPARED_KEY))
        }
    } catch(e:EOFException){ throw IllegalArgumentException("Truncated GLB",e) }
    catch(e:JSONException){ throw IllegalArgumentException("Invalid prepared metadata: ${e.message}",e) }

    private inline fun <reified T> typed(o:JSONObject,key:String):T {
        require(o.has(key)&&!o.isNull(key)){"Missing $key"}
        val v=o.get(key);require(v is T){"$key has the wrong type"};return v
    }
    private fun finite(o:JSONObject,key:String):Double=typed<Number>(o,key).toDouble().also{require(it.isFinite()){"$key is not finite"}}

    internal fun parse(value:Any):PreparedModelReference {
        require(value is JSONObject){"Prepared metadata is not an object"}
        val j=value
        val version=finite(j,"version").also{require(it==1.0||it==2.0){"Unsupported prepared metadata version $it"}}.toInt()
        val keys=j.keys().asSequence().map{it as String}.toSet()
        val allowed=if(version==1)V1_KEYS else V2_KEYS
        require(keys.all{it in allowed}){"Unexpected prepared metadata fields ${keys-allowed}"}
        val assumed=typed<Boolean>(j,"referenceAssumed");require(!assumed){"Explicit preparation cannot assume its reference"}
        val operation=typed<String>(j,"operation").let{t->PreparationOperation.entries.firstOrNull{it.token==t}}
        require(operation==if(version==1)PreparationOperation.SAME_FRAME_VERTEX_REPROJECTION else PreparationOperation.CROSS_FRAME_VERTEX_REPROJECTION){
            "Operation does not match version"}
        val hash=typed<String>(j,"sourceSha256");require(hash.matches(Regex("[0-9a-f]{64}"))){"Invalid source fingerprint"}
        val metadata=ModelGeoreferenceCodec.decode(typed<JSONObject>(j,"declaration").toString())
        require(metadata.sourceSha256==null||metadata.sourceSha256==hash){"Declaration fingerprint disagrees"}
        val radius=finite(j,"maxRadiusM");val rounding=finite(j,"maxRoundingM")
        require(radius>0&&rounding>=0){"Invalid preparation tolerances"}
        if(version==1)return PreparedModelReference(1,operation,metadata,hash,radius,rounding,metadata.origin,false,null,null,null)
        val o=typed<JSONObject>(j,"targetOrigin")
        require(o.keys().asSequence().all{it in ORIGIN_KEYS}){"Unexpected target origin fields"}
        val target=ModelEnuOrigin(finite(o,"latitudeDeg"),finite(o,"longitudeDeg"),finite(o,"ellipsoidalHeightM"),
            typed(o,"frameId"),finite(o,"epochYear"))
        require(metadata.origin.epochYear!=null&&target.epochYear==metadata.origin.epochYear){"Source and target epochs differ"}
        require(target.frameId!=metadata.origin.frameId){"Cross-frame preparation with identical frames"}
        val status=typed<String>(j,"status").let{s->ProductStatus.entries.firstOrNull{it.name==s}}
        require(status==ProductStatus.VERIFIED_LEGACY){"Unsupported transformation status"}
        val description=typed<String>(j,"transformation").also{require(it.isNotBlank()){"Blank transformation"}}
        val datasets=if(!j.has("datasetVersions"))null else typed<JSONArray>(j,"datasetVersions").let{a->
            (0 until a.length()).map{i->a.get(i).also{require(it is String&&it.isNotBlank()){"Invalid dataset version"}} as String}}
        return PreparedModelReference(2,operation,metadata,hash,radius,rounding,target,false,description,status,datasets)
    }
}
