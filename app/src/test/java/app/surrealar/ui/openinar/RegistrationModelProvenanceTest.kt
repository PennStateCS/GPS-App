package app.surrealar.ui.openinar

import android.app.Application
import io.github.pennstatecs.geokit.models.georef.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(application=Application::class)
class RegistrationModelProvenanceTest {
    @get:Rule val tmp=TemporaryFolder()
    private val frame="itrf2014"
    private val epoch=2026.5

    private fun declaration(frameId:String=frame,epochYear:Double?=epoch,axes:String="WEST_UP_NORTH"):JSONObject {
        val ref=ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC,frameId,epochYear,1.0,1.0,
            ModelHeightReference.ELLIPSOIDAL,null,null,null,null)
        val origin=ModelEnuOrigin(40.0,-76.0,300.0,frameId,epochYear)
        return JSONObject(ModelGeoreferenceCodec.encode(ModelGeoreferenceMetadata(
            ref,origin,null,null,"longitude latitude height",axes,null)))
    }

    private fun glb(extras:JSONObject):File {
        val json=JSONObject().put("asset",JSONObject().put("version","2.0").put("extras",extras)).toString()
        val bytes=(json+" ".repeat((4-json.toByteArray(Charsets.UTF_8).size%4)%4)).toByteArray(Charsets.UTF_8)
        val buffer=ByteBuffer.allocate(20+bytes.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0x46546c67).putInt(2).putInt(buffer.capacity())
            .putInt(bytes.size).putInt(0x4e4f534a).put(bytes)
        return tmp.newFile(java.util.UUID.randomUUID().toString()+".glb").apply { writeBytes(buffer.array()) }
    }

    private fun prepared(frameId:String=frame,epochYear:Double?=epoch,axes:String="WEST_UP_NORTH"):File {
        val marker=JSONObject().put("version",1).put("sourceSha256","a".repeat(64))
            .put("declaration",declaration(frameId,epochYear,axes))
            .put("operation","same-frame-vertex-reprojection")
            .put("maxRadiusM",1000.0).put("maxRoundingM",.001).put("referenceAssumed",false)
        return glb(JSONObject().put("geokitPreparedReference",marker))
    }

    private fun reject(file:File,anchorFrame:String=frame,anchorEpoch:Double=epoch) {
        try {
            RegistrationModelProvenance.inspect(file,anchorFrame,anchorEpoch)
            fail("Expected incompatible or invalid model provenance to be refused")
        } catch (_:IllegalArgumentException) {}
    }

    @Test fun undeclaredModelRemainsUsableButUnverified() {
        assertTrue(RegistrationModelProvenance.inspect(glb(JSONObject()),frame,epoch)
            .contains("not established"))
    }

    @Test fun preparedMetadataMatchesFrameEpochAndSupportedAlias() {
        val f=prepared()
        assertTrue(RegistrationModelProvenance.inspect(f,frame,epoch).contains("compatible"))
        assertTrue(RegistrationModelProvenance.inspect(f,"wgs84-as-itrf2014",epoch).contains("compatible"))
        reject(f,"itrf2020")
        reject(f,anchorEpoch=epoch+.001)
        reject(prepared(epochYear=null))
        reject(prepared(axes="ENU"))
    }

    @Test fun unpreparedDeclarationsAndMalformedMarkersAreRefused() {
        reject(glb(JSONObject().put("geokitSourceReference",declaration())))
        reject(glb(JSONObject().put("geokitPreparedReference",JSONObject().put("version",99))))
        reject(tmp.newFile("truncated.glb").apply { writeText("bad") })
    }
}
