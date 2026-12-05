package app.surrealar.ui.viewpoints

import app.surrealar.coords.ConvertedPosition
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import app.surrealar.domain.model.FileType
import app.surrealar.settings.model.*
import app.surrealar.ui.openinar.placement.CanonicalPlacement
import app.surrealar.ui.openinar.placement.withCanonicalPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import org.junit.Assert.*
import org.junit.Test

class CoordinateScreenReferenceTest {
    private val c=Coordinate(id="p",name="Point",latitude=40.0,longitude=-76.0,
        altitude=100.0,timestamp=1700000000000L,icon="",color=0)

    @Test fun unknownCrsAndInconsistentFrameAreVisible() {
        val unknown=CoordinateReferenceDetails.rows(c.copy(crsEpsg=null),CoordinateSystemSettings())
        assertTrue(unknown.any { it.value.contains("legacy display assumes") })
        val mismatch=CoordinateReferenceDetails.rows(c.copy(crsEpsg=4979,sourceFrame="nad83-2011"),
            CoordinateSystemSettings())
        assertTrue(mismatch.any { it.value.contains("mismatch") })
    }

    @Test fun clipboardLabelsActualGeographicFallback() {
        val p=ConvertedPosition(HorizontalSystem.GEOGRAPHIC,OutputDatum.ITRF2020,LinearUnit.METERS,
            40.0,-76.0,null,null,null,VerticalReference.ELLIPSOIDAL,null,
            heightUnavailableReason="No height",epochYear=2026.5,systemNote="Grid unavailable")
        assertNull(CoordinateClipboardText.grid(p))
        val text=CoordinateClipboardText.complete(p)
        assertTrue(text.contains("ITRF2020 epoch 2026.500"))
        assertTrue(text.contains("Grid unavailable"))
        assertTrue(text.contains("No height"))
    }

    @Test fun modelDefaultsAndOverridesUseRendererResolver() {
        val model=Model(id="m",name="Model",fileName="m.glb",filePath="m.glb",fileSize=0L,dateAdded=0L,
            fileType=FileType.MESH_MODEL,defaultScale=2.0,defaultYawDeg=15.0,originOffsetXM=1.0)
        // The adjustment (default scale 2, yaw-override 25, move east .125) is stored canonically; the
        // origin preset and the model's default origin offset come from the retained metadata.
        val point=c.copy(modelPlacementOrigin="BOTTOM_CENTER").withCanonicalPlacement(
            CanonicalPlacement.fromResolved(ModelPlacement(scale=2f,yawDeg=25f,moveEastM=.125f)))
        val placement=CoordinateModelPlacementDetails.resolve(point,model)
        assertEquals(2f,placement.scale,1e-5f)
        assertEquals(25f,placement.yawDeg,1e-3f)
        assertEquals(1f,placement.originOffsetXM,0f)
        assertEquals(.125f,placement.moveEastM,1e-5f)
        assertEquals("BOTTOM_CENTER",placement.placementOrigin.name)
    }
}
