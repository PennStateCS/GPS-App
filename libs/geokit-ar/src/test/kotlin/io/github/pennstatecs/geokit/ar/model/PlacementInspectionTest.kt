package io.github.pennstatecs.geokit.ar.model

import org.junit.Assert.*
import org.junit.Test

class PlacementInspectionTest {
    @Test fun verticalContactAndCorrection() {
        val bounds=ModelBounds.fromMinMax(-1f,-2f,-1f,1f,2f,1f)
        val extent=PlacementInspection.extent(bounds,ModelPlacementOrigin.ORIGIN,Vec3(0f,0f,0f),
            .5,.5,1.0,0.0,0.0)
        assertEquals(-1.0,extent.bottomM,1e-9)
        assertEquals(3.0,extent.topM,1e-9)
        val result=PlacementInspection.inspect(extent.bottomM,extent.topM,.5,.02,.02)
        assertEquals(PlacementInspection.Contact.BELOW_REFERENCE,result.contact)
        assertEquals(25,result.belowReferenceHeightPercent)
        assertEquals(1.5,result.suggestedVerticalOffsetM,1e-9)
        assertEquals(PlacementInspection.Contact.ON_REFERENCE,PlacementInspection.inspect(.01,4.01,0.0,.02,.02).contact)
        assertEquals(PlacementInspection.Contact.ABOVE_REFERENCE,PlacementInspection.inspect(1.0,5.0,0.0,.02,.02).contact)
    }
    @Test fun flatnessDependsOnBothHorizontalDimensions() {
        assertTrue(PlacementInspection.isFlat(10.0,5.0,.1,1.0,.15))
        assertFalse(PlacementInspection.isFlat(10.0,.1,.1,1.0,.15))
    }
}
