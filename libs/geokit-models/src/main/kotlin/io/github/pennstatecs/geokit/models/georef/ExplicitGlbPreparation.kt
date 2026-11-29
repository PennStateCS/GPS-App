package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.datum.*
import io.github.pennstatecs.geokit.status.ProductStatus
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import org.json.JSONObject
import org.json.JSONArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** Explicit, same-frame conversion of static baked coordinates. No frame
 * transformation or epoch propagation. Only orientation-preserving axis mappings.
 * Positions and directional attributes are rewritten; other GLB data is retained.
 * Nonidentity scene transforms and unsupported layouts are rejected. */
public object ExplicitGlbPreparation {
    public const val PREPARED_KEY:String="geokitPreparedReference"
    /** Caller must establish geoid identity and version if an undulation is supplied.
     * Radius and rounding budgets are in metres. Throws on unsupported or invalid data.
     * Source coordinate quantization and nonlinear edge approximation are not corrected. */
    public fun prepare(bytes:ByteArray,metadata:ModelGeoreferenceMetadata,
        undulation:ModelUndulation?,maxRadiusM:Double,maxRoundingM:Double):ByteArray =
        prepareInternal(bytes,metadata,undulation,maxRadiusM,maxRoundingM,null)

    /** Convert into a target frame at the SAME known coordinate epoch. Only the
     * established default registry is used; no beta or guessed transformations.
     * The output origin is the transformed source origin, not a propagated point. */
    public fun prepareInFrame(bytes:ByteArray,metadata:ModelGeoreferenceMetadata,
        undulation:ModelUndulation?,targetFrameId:String,targetEpochYear:Double,
        maxRadiusM:Double,maxRoundingM:Double):ByteArray {
        require(targetEpochYear.isFinite()&&metadata.origin.epochYear==targetEpochYear){"Coordinate epoch mismatch"}
        val lookup=FrameTransformationRegistry.DEFAULT.find(metadata.origin.frameId,targetFrameId,CoordinateEpoch(targetEpochYear))
        require(lookup is FrameTransformationLookup.Available&&lookup.status==ProductStatus.VERIFIED_LEGACY){"No established frame transformation"}
        return prepareInternal(bytes,metadata,undulation,maxRadiusM,maxRoundingM,lookup)
    }

    /** Every rejection is an IllegalArgumentException (org.json access errors on a malformed document included). */
    private fun prepareInternal(bytes:ByteArray,metadata:ModelGeoreferenceMetadata,
        undulation:ModelUndulation?,maxRadiusM:Double,maxRoundingM:Double,
        transformation:FrameTransformationLookup.Available?):ByteArray =
        try { prepareChecked(bytes,metadata,undulation,maxRadiusM,maxRoundingM,transformation) }
        catch(e:org.json.JSONException){ throw IllegalArgumentException("Invalid glTF JSON: ${e.message}",e) }
        catch(e:ClassCastException){ throw IllegalArgumentException("Invalid glTF JSON value type",e) }

    private fun prepareChecked(bytes:ByteArray,metadata:ModelGeoreferenceMetadata,
        undulation:ModelUndulation?,maxRadiusM:Double,maxRoundingM:Double,
        transformation:FrameTransformationLookup.Available?):ByteArray {
        require(bytes.size<=GlbGeoreferenceReprojector.MAX_FILE_BYTES)
        require(maxRadiusM.isFinite()&&maxRadiusM>0&&maxRoundingM.isFinite()&&maxRoundingM>=0)
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        require(metadata.sourceSha256==null||metadata.sourceSha256==hash)
        val glb=requireNotNull(GlbContainer.parse(bytes));val json=requireNotNull(glb.json);val bin=requireNotNull(glb.bin)
        require(json.length<=GlbGeoreferenceDetector.MAX_JSON_BYTES)
        val root=BoundedJson.parseObject(glb.text(json),GlbGeoreferenceDetector.MAX_JSON_BYTES)
        val asset=root.getJSONObject("asset")
        val extras=asset.optJSONObject("extras")?:JSONObject().also{require(!asset.has("extras"));asset.put("extras",it)}
        require(!extras.has(PREPARED_KEY)&&!extras.has(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY))
        if(extras.has(ModelDeclarationReader.EMBEDDED_KEY)){
            val embedded=ModelGeoreferenceCodec.decode(extras.getJSONObject(ModelDeclarationReader.EMBEDDED_KEY).toString())
            require(embedded.sourceSha256==null&&ModelGeoreferenceCodec.encode(embedded)==ModelGeoreferenceCodec.encode(metadata))
        }else require(metadata.sourceSha256!=null){"External declaration must bind source bytes"}
        val r=metadata.reference;val o=metadata.origin
        require(r.frameId==o.frameId&&r.epochYear==o.epochYear)
        val mapper=ModelCoordinateMapper(r,o,undulation)
        val transformedOrigin=transformation?.apply(GeodeticPosition(o.latitudeDeg,o.longitudeDeg,o.ellipsoidalHeightM))
        val targetOrigin=if(transformedOrigin==null)o else ModelEnuOrigin(transformedOrigin.latDeg,transformedOrigin.lonDeg,
            transformedOrigin.heightM,requireNotNull(transformation).transformation.target.id,o.epochYear)
        val targetLocal=LocalEnu(targetOrigin.latitudeDeg,targetOrigin.longitudeDeg,targetOrigin.ellipsoidalHeightM,
            requireNotNull(ReferenceFrame.fromId(targetOrigin.frameId)).ellipsoid)
        // Canonical geographic/projected input is X east, Y north, Z height.
        // Legacy Y-up is X east, Y height, Z south. Both are right handed.
        val canonical=when(r.kind){
            ModelCoordinateKind.GEOGRAPHIC->"LONGITUDE_LATITUDE_HEIGHT"
            ModelCoordinateKind.UTM,ModelCoordinateKind.STATE_PLANE_83->"EAST_NORTH_HEIGHT"
            ModelCoordinateKind.ECEF->"ECEF_XYZ"
        }
        val legacy=metadata.sourceAxes=="LONGITUDE_HEIGHT_NEGATIVE_LATITUDE"&&r.kind==ModelCoordinateKind.GEOGRAPHIC
        require(metadata.sourceAxes==canonical||legacy)
        fun map(v:MeshPoint):MeshPoint{
            val canonicalPoint=if(legacy)MeshPoint(v.x,-v.z,v.y)else v
            val e=if(transformation==null)mapper.toEnu(canonicalPoint) else {
                val q=transformation.apply(mapper.geographic(canonicalPoint))
                require(q.latDeg in -90.0..90.0&&q.lonDeg in -180.0..180.0&&q.heightM.isFinite())
                val enu=targetLocal.toEnu(q.latDeg,q.lonDeg,q.heightM)
                MeshPoint(enu[0],enu[1],enu[2])
            }
            return when(metadata.outputAxes){
                "ENU"->e
                "WEST_UP_NORTH"->MeshPoint(-e.x,e.z,e.y)
                "EAST_UP_SOUTH"->MeshPoint(e.x,e.z,-e.y)
                else->error("Unknown output axes")
            }
        }
        val meshes=root.getJSONArray("meshes");val ids=linkedSetOf<Int>()
        for(i in 0 until meshes.length()){
            val ps=meshes.getJSONObject(i).getJSONArray("primitives")
            for(j in 0 until ps.length())ids.add(ps.getJSONObject(j).getJSONObject("attributes").getInt("POSITION"))
        }
        require(ids.isNotEmpty()&&ids.size<=4096)
        val src=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val directions=LegacyReprojectionLayout.inspect(root,ids,bin.length.toLong(),src,bin.contentStart.toLong())
        val accessors=root.getJSONArray("accessors");val views=root.getJSONArray("bufferViews")
        // Reuse validated layout arithmetic. Identical POSITION aliases share output.
        data class Range(val start:Int,val stride:Int,val count:Int)
        val ranges=linkedMapOf<Range,MutableList<JSONObject>>()
        for(id in ids){
            val a=accessors.getJSONObject(id);val v=views.getJSONObject(a.getInt("bufferView"))
            val range=Range(v.optInt("byteOffset",0)+a.optInt("byteOffset",0),v.optInt("byteStride",12).let{if(it==0)12 else it},a.getInt("count"))
            ranges.getOrPut(range){mutableListOf()}.add(a)
        }
        // Private copy retains all buffers and attributes. No per-vertex retained objects.
        val staged=bytes.copyOf();val dst=ByteBuffer.wrap(staged).order(ByteOrder.LITTLE_ENDIAN)
        for((range,aliases) in ranges){
            val lo=DoubleArray(3){Double.POSITIVE_INFINITY};val hi=DoubleArray(3){Double.NEGATIVE_INFINITY}
            for(i in 0 until range.count){
                val at=bin.contentStart+range.start+i*range.stride
                val q=map(MeshPoint(src.getFloat(at).toDouble(),src.getFloat(at+4).toDouble(),src.getFloat(at+8).toDouble()))
                require(q.norm()<=maxRadiusM)
                val f=floatArrayOf(q.x.toFloat(),q.y.toFloat(),q.z.toFloat())
                require(f.all{it.isFinite()}&&MeshPoint(f[0].toDouble(),f[1].toDouble(),f[2].toDouble()).minus(q).norm()<=maxRoundingM)
                for(k in 0..2){dst.putFloat(at+k*4,f[k]);lo[k]=min(lo[k],f[k].toDouble());hi[k]=max(hi[k],f[k].toDouble())}
            }
            for(a in aliases){a.put("min",JSONArray(lo.toList()));a.put("max",JSONArray(hi.toList()))}
        }
        // Central differences in source units; compare two step sizes and reject
        // discontinuities, domain boundaries and poorly conditioned derivatives.
        fun differential(v:MeshPoint):Array<MeshPoint>{
            val geographic=r.kind==ModelCoordinateKind.GEOGRAPHIC
            return Array(3){k->
                val angular=geographic&&if(legacy)k!=1 else k!=2
                val step=if(angular)1e-5 else 0.1/(if((legacy&&k==1)||(!legacy&&k==2))r.verticalMetresPerUnit else r.horizontalMetresPerUnit)
                fun delta(s:Double):MeshPoint{
                    val d=when(k){0->MeshPoint(s,0.0,0.0);1->MeshPoint(0.0,s,0.0);else->MeshPoint(0.0,0.0,s)}
                    return (map(v+d)-map(v-d))*(0.5/s)
                }
                val coarse=delta(step);val fine=delta(step/2)
                require((coarse-fine).norm()<=1e-5*maxOf(1.0,fine.norm())){"Unstable coordinate differential"}
                fine
            }
        }
        LegacyReprojectionLayout.transformDirections(directions,src,bin.contentStart.toLong(),
            LocalEnu(o.latitudeDeg,o.longitudeDeg,o.ellipsoidalHeightM),dst,bin.contentStart.toLong(),::differential)
        extras.remove(ModelDeclarationReader.EMBEDDED_KEY)
        val provenance=JSONObject().put("version",if(transformation==null)1 else 2).put("sourceSha256",hash)
            .put("declaration",JSONObject(ModelGeoreferenceCodec.encode(metadata)))
            .put("operation",if(transformation==null)"same-frame-vertex-reprojection" else "cross-frame-vertex-reprojection").put("maxRadiusM",maxRadiusM)
            .put("maxRoundingM",maxRoundingM).put("referenceAssumed",false)
        if(transformation!=null){
            provenance.put("targetOrigin",JSONObject().put("latitudeDeg",targetOrigin.latitudeDeg)
                .put("longitudeDeg",targetOrigin.longitudeDeg).put("ellipsoidalHeightM",targetOrigin.ellipsoidalHeightM)
                .put("frameId",targetOrigin.frameId).put("epochYear",targetOrigin.epochYear))
                .put("transformation",transformation.transformation.description)
                .put("status",transformation.status.name)
                .put("datasetVersions",JSONArray(transformation.transformation.datasetVersions))
        }
        extras.put(PREPARED_KEY,provenance)
        val result=requireNotNull(GlbContainer.parse(staged)).rewriteJson(root.toString().toByteArray(Charsets.UTF_8))
        require(result.size<=GlbGeoreferenceReprojector.MAX_FILE_BYTES)
        return result
    }

    /** SOURCE-declaration check: true only when the declaration's own frame and coordinate epoch are identical to
     * the caller's and its output axes are WEST_UP_NORTH. Unknown epoch is not evidence of compatibility; no implicit
     * WGS84/ITRF equivalence. Meaningful for same-frame preparation only: a PREPARED model must be checked with
     * [PreparedModelReference.placementCompatible], which uses the prepared target frame and epoch (they differ from
     * the source after cross-frame preparation). */
    public fun placementCompatible(metadata:ModelGeoreferenceMetadata,frameId:String,epochYear:Double?):Boolean =
        metadata.origin.frameId==frameId&&epochYear!=null&&epochYear.isFinite()&&metadata.origin.epochYear==epochYear&&
            metadata.outputAxes=="WEST_UP_NORTH"
}
