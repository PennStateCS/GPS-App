package io.github.pennstatecs.geokit.exchange

import org.junit.Assert.*
import org.junit.Test

class PointExchangeTest {
    @Test fun csvRoundTrip() {
        val p=ExchangePoint("A,1",123.45,-6.7,null,"line 1\r\nline \"2\"")
        val q=SurveyPointCsv.decode(SurveyPointCsv.encode(listOf(p))).single()
        assertEquals(p.id,q.id); assertEquals(p.description,q.description)
        assertEquals(p.x,q.x,0.0);assertEquals(p.y,q.y,0.0);assertNull(q.z)
        assertTrue(SurveyPointCsv.decode(SurveyPointCsv.encode(emptyList())).isEmpty())
    }
    @Test fun csvRejectsBadRecords() {
        val header="id,x,y,z,description\n"
        for(row in listOf("a,NaN,2,,x","a,1,2","a,1,2,,\"open","a,1,2,,\"x\"oops"))
            assertTrue(runCatching{SurveyPointCsv.decode(header+row)}.isFailure)
    }
    @Test fun wktPoints() {
        val p=PointWkt.decode("point z (-7.6e1 41 .5)","P")
        assertEquals(-76.0,p.x,0.0);assertEquals(.5,p.z!!,0.0)
        assertEquals("POINT Z (-76.0 41.0 0.5)",PointWkt.encode(p))
        assertNull(PointWkt.decode("POINT (1 2)","x").z)
        for(s in listOf("POINT EMPTY","POINT (1 2 3)","POINT Z (1 2)","POINT (1e999 2)","LINESTRING (1 2,3 4)"))
            assertTrue(runCatching{PointWkt.decode(s,"x")}.isFailure)
    }
    @Test fun geoJsonPointAndEscaping() {
        val json=GeoJsonPoints.encodeWgs84(listOf(ExchangePoint("a\"b",-76.0,41.0,null,"line\n")))
        assertEquals("{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"id\":\"a\\\"b\",\"geometry\":{\"type\":\"Point\",\"coordinates\":[-76.0,41.0]},\"properties\":{\"description\":\"line\\u000a\"}}]}",json)
        assertTrue(runCatching{GeoJsonPoints.encodeWgs84(listOf(ExchangePoint("bad",500000.0,41.0,null)))}.isFailure)
    }
}
