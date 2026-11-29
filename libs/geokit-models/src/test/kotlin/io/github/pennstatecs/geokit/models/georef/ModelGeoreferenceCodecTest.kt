package io.github.pennstatecs.geokit.models.georef

import org.junit.Assert.*
import org.junit.Test

class ModelGeoreferenceCodecTest {
    @Test fun roundTripAndStrictVersion(){
        val r=ModelCoordinateReference(ModelCoordinateKind.UTM,"wgs84",2026.0,1.0,.3048,
            ModelHeightReference.ORTHOMETRIC,"EGM2008",18,'N',null)
        val o=ModelEnuOrigin(41.0,-75.0,100.0,"wgs84",2026.0)
        val m=ModelGeoreferenceMetadata(r,o,"EGM2008","dataset-v1","EAST_NORTH_HEIGHT","ENU",null)
        val encoded=ModelGeoreferenceCodec.encode(m)
        val decoded=ModelGeoreferenceCodec.decode(encoded)
        assertEquals(18,decoded.reference.utmZone)
        assertEquals(.3048,decoded.reference.verticalMetresPerUnit,0.0)
        assertEquals("dataset-v1",decoded.geoidDataVersion)
        assertEquals("ENU",decoded.outputAxes)
        assertTrue(runCatching{ModelGeoreferenceCodec.decode(encoded.replace("\"version\":1","\"version\":2"))}.isFailure)
        assertTrue(runCatching{ModelGeoreferenceMetadata(r,o,null,null,"xyz","ENU",null)}.isFailure)
    }
}
