package app.surrealar.data.repository.mapper

import app.surrealar.data.local.entity.CoordinateEntity
import org.junit.Assert.*
import org.junit.Test

class CoordinateSpatialQueriesTest {
    private fun row(id:String,epsg:Int?,frame:String?=null,lon:Double=-76.0) =
        CoordinateEntity(id=id,name=id,latitude=41.0,longitude=lon,altitude=100.0,
            timestamp=1700000000000L,icon="",color=0,crsEpsg=epsg,sourceFrame=frame)

    @Test fun nullCrsUsesDisplayFallbackOnlyWhenFrameAlsoUnknown() {
        val legacy=row("legacy",null)
        val known=row("known",4326,lon=-76.01)
        val unsupported=row("unsupported",999999)
        val conflicting=row("conflicting",null,"nad83-2011")
        val rows=listOf(legacy,known,unsupported,conflicting)
        assertEquals(listOf(legacy,known),CoordinateSpatialQueries.nearest(rows,41.0,-76.0,10))
        assertEquals(listOf(legacy,known),CoordinateSpatialQueries.within(rows,40.0,-77.0,42.0,-75.0))
        assertNull(legacy.crsEpsg)
        assertNull(legacy.sourceFrame)
    }
}
