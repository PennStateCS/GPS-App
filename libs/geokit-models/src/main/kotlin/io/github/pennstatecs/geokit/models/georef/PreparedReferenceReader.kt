package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import io.github.pennstatecs.geokit.models.glb.GlbContainer
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** Parsed preparation provenance, not a certification of geographic accuracy. */
public class PreparedModelReference internal constructor(
    public val metadata:ModelGeoreferenceMetadata,public val sourceSha256:String,
    public val maxRadiusM:Double,public val maxRoundingM:Double,
    public val targetOrigin:ModelEnuOrigin,public val transformationDescription:String?
)

public object PreparedReferenceReader {
    /** Null only when the marker is absent. Invalid or conflicting metadata throws.
     * Reads the bounded JSON chunk, not the complete geometry. */
    public fun read(file:File):PreparedModelReference?=RandomAccessFile(file,"r").use{input->
        val h=GlbContainer.readHead(input);h.require(GlbContainer.HEAD_BYTES)
        require(h.magic==GlbContainer.MAGIC&&h.version==GlbContainer.VERSION_2&&
            GlbContainer.unsigned(h.declaredLength)==input.length()&&h.firstChunkType==GlbContainer.CHUNK_JSON)
        require(h.firstChunkLength in 1..GlbGeoreferenceDetector.MAX_JSON_BYTES&&h.firstChunkLength%4==0&&
            20L+h.firstChunkLength<=input.length())
        val data=ByteArray(h.firstChunkLength);input.readFully(data)
        val extras=BoundedJson.parseObject(String(data,Charsets.UTF_8),GlbGeoreferenceDetector.MAX_JSON_BYTES)
            .optJSONObject("asset")?.optJSONObject("extras")
        if(extras==null||!extras.has(ExplicitGlbPreparation.PREPARED_KEY))return null
        require(!extras.has(ModelDeclarationReader.EMBEDDED_KEY)&&!extras.has(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY))
        val j=extras.getJSONObject(ExplicitGlbPreparation.PREPARED_KEY)
        val version=(j.get("version") as? Number)?.toDouble()
        require(version in setOf(1.0,2.0)&&j.get("referenceAssumed")==false)
        require(j.get("operation")==if(version==1.0)"same-frame-vertex-reprojection" else "cross-frame-vertex-reprojection")
        val hash=j.get("sourceSha256") as String;require(hash.matches(Regex("[0-9a-f]{64}")))
        val metadata=ModelGeoreferenceCodec.decode(j.getJSONObject("declaration").toString())
        require(metadata.sourceSha256==null||metadata.sourceSha256==hash)
        val radius=(j.get("maxRadiusM") as Number).toDouble()
        val rounding=(j.get("maxRoundingM") as Number).toDouble()
        require(radius.isFinite()&&radius>0&&rounding.isFinite()&&rounding>=0)
        val target=if(version==1.0)metadata.origin else {
            val o=j.getJSONObject("targetOrigin")
            fun number(key:String)=(o.get(key) as Number).toDouble()
            ModelEnuOrigin(number("latitudeDeg"),number("longitudeDeg"),number("ellipsoidalHeightM"),
                o.get("frameId") as String,number("epochYear")).also{
                require(it.epochYear==metadata.origin.epochYear)
            }
        }
        val description=if(version==1.0)null else {
            require(j.get("status")=="VERIFIED_LEGACY")
            (j.get("transformation") as String).also{require(it.isNotBlank())}
        }
        PreparedModelReference(metadata,hash,radius,rounding,target,description)
    }
}
