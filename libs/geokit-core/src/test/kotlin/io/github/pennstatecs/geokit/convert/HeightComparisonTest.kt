package io.github.pennstatecs.geokit.convert

import kotlin.test.*
import io.github.pennstatecs.geokit.convert.HeightComparison
import io.github.pennstatecs.geokit.convert.HeightComparison.Height
import io.github.pennstatecs.geokit.convert.HeightComparison.Kind
import io.github.pennstatecs.geokit.convert.HeightComparison.Reason

class HeightComparisonTest {
    private fun height(v:Double?,epoch:Double?=null,model:String?="GEOID18",version:String?="v1")=
        Height(Kind.ORTHOMETRIC,v,"NAVD88","NAD83(2011)",model,version,epoch,false,false)
    @Test fun compatibleAndUnavailable(){
        assertEquals(0.0,HeightComparison.compare(height(10.0),height(10.0)).deltaM)
        assertEquals(2.0,HeightComparison.compare(height(10.0),height(12.0)).deltaM)
        assertEquals(Reason.GEOID_MISMATCH,HeightComparison.compare(height(10.0),height(12.0,version="v2")).reason)
        assertEquals(Reason.EPOCH_MISMATCH,HeightComparison.compare(height(10.0,2020.0),height(12.0,2021.0)).reason)
        assertEquals(Reason.HEIGHT_UNAVAILABLE,HeightComparison.compare(height(null),height(12.0)).reason)
    }
}
