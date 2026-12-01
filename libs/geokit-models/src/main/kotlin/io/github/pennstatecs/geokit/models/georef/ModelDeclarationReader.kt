package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.BoundedJson
import io.github.pennstatecs.geokit.models.glb.GlbContainer
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import org.json.JSONObject

/** Explicit source declarations take precedence over the legacy geographic heuristic.
 * Embedded declarations cannot hash the whole enclosing file; sidecar declarations
 * must bind to the exact source bytes. Neither establishes real-world accuracy. */
public sealed class ModelDeclaration {
    public object Absent : ModelDeclaration()
    public class Declared(public val metadata:ModelGeoreferenceMetadata) : ModelDeclaration()
    public class Rejected(public val reason:String) : ModelDeclaration()
}

/**
 * Reads an explicit source-coordinate declaration from a prepared model as a [ModelDeclaration],
 * without loading geometry. A declaration is either an embedded [EMBEDDED_KEY] block in the GLB's
 * `asset.extras`, or a sidecar file bound to the source by SHA-256. Only bounded JSON is read; a
 * malformed container, a sidecar whose hash does not match the source, an embedded block that tries
 * to hash its enclosing file, or conflicting embedded and sidecar declarations yield
 * [ModelDeclaration.Rejected] — never a silent [ModelDeclaration.Absent].
 */
public object ModelDeclarationReader {
    public const val EMBEDDED_KEY:String="geokitSourceReference"
    /** Inspect bounded JSON without loading geometry. If a sidecar is supplied,
     * require a matching SHA-256 and reject conflicting embedded declarations.
     * A malformed container or declaration is never treated as absent. */
    public fun read(source:File,sidecar:File?):ModelDeclaration {
        return try {
            val embedded=RandomAccessFile(source,"r").use{input->
                val h=GlbContainer.readHead(input);h.require(GlbContainer.HEAD_BYTES)
                require(h.magic==GlbContainer.MAGIC&&h.version==GlbContainer.VERSION_2&&
                    GlbContainer.unsigned(h.declaredLength)==input.length()&&h.firstChunkType==GlbContainer.CHUNK_JSON)
                require(h.firstChunkLength in 1..GlbGeoreferenceDetector.MAX_JSON_BYTES&&h.firstChunkLength%4==0&&
                    20L+h.firstChunkLength<=input.length())
                val data=ByteArray(h.firstChunkLength);input.readFully(data)
                val extras=BoundedJson.parseObject(String(data,Charsets.UTF_8),GlbGeoreferenceDetector.MAX_JSON_BYTES)
                    .optJSONObject("asset")?.optJSONObject("extras")
                if(extras?.has(ExplicitGlbPreparation.PREPARED_KEY)==true)throw IllegalArgumentException("Already explicitly prepared")
                if(extras?.has(EMBEDDED_KEY)==true){
                    require(!extras.has(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY)){"Conflicting prepared marker"}
                    ModelGeoreferenceCodec.decode(extras.getJSONObject(EMBEDDED_KEY).toString()).also{
                        require(it.sourceSha256==null){"Embedded source hash cannot bind its enclosing file"}
                    }
                }else null
            }
            if(sidecar==null)return embedded?.let{ModelDeclaration.Declared(it)}?:ModelDeclaration.Absent
            require(embedded==null){"Multiple source declarations"}
            val text=RandomAccessFile(sidecar,"r").use{input->
                val size=input.length();require(size in 1L..65536L)
                val data=ByteArray(size.toInt());input.readFully(data);require(input.length()==size)
                String(data,Charsets.UTF_8)
            }
            val metadata=ModelGeoreferenceCodec.decode(text)
            require(metadata.sourceSha256!=null&&metadata.sourceSha256==sha256(source)){"Source fingerprint mismatch"}
            ModelDeclaration.Declared(metadata)
        }catch(e:Exception){ModelDeclaration.Rejected("Invalid or conflicting model coordinate declaration")}
    }

    private fun sha256(file:File):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->
            val buffer=ByteArray(65536)
            var count=0L
            while(true){val n=input.read(buffer);if(n<0)break;if(n==0)continue
                count+=n;require(count<=150L*1024*1024);digest.update(buffer,0,n)}
        }
        return digest.digest().joinToString(""){"%02x".format(it)}
    }
}
