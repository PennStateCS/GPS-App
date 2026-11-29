package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.local.LocalEnu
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
        undulation:ModelUndulation?,maxRadiusM:Double,maxRoundingM:Double):ByteArray {
        require(bytes.size<=GlbGeoreferenceReprojector.MAX_FILE_BYTES)
        require(maxRadiusM.isFinite()&&maxRadiusM>0&&maxRoundingM.isFinite()&&maxRoundingM>=0)
        val hash=MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
        require(metadata.sourceSha256==null||metadata.sourceSha256==hash)
        val glb=requireNotNull(GlbContainer.parse(bytes));val json=requireNotNull(glb.json);val bin=requireNotNull(glb.bin)
        require(json.length<=GlbGeoreferenceDetector.MAX_JSON_BYTES)
        val root=JSONObject(glb.text(json))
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
            val e=mapper.toEnu(if(legacy)MeshPoint(v.x,-v.z,v.y)else v)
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
        extras.put(PREPARED_KEY,JSONObject().put("version",1).put("sourceSha256",hash)
            .put("declaration",JSONObject(ModelGeoreferenceCodec.encode(metadata)))
            .put("operation","same-frame-vertex-reprojection").put("maxRadiusM",maxRadiusM)
            .put("maxRoundingM",maxRoundingM).put("referenceAssumed",false))
        val result=requireNotNull(GlbContainer.parse(staged)).rewriteJson(root.toString().toByteArray(Charsets.UTF_8))
        require(result.size<=GlbGeoreferenceReprojector.MAX_FILE_BYTES)
        return result
    }

    /** True only for an identical declared frame and coordinate epoch. Unknown
     * epoch is not evidence of compatibility. No implicit WGS84/ITRF equivalence. */
    public fun placementCompatible(metadata:ModelGeoreferenceMetadata,frameId:String,epochYear:Double?):Boolean =
        metadata.origin.frameId==frameId&&epochYear!=null&&epochYear.isFinite()&&metadata.origin.epochYear==epochYear&&
            metadata.outputAxes=="WEST_UP_NORTH"
}
