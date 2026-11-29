package io.github.pennstatecs.geokit.survey
import org.junit.Assert.*
import org.junit.Test

class SurveyGeometryTest {
    @Test fun forwardInverse() {
        val a=SurveyPoint2D(500000.0,4500000.0)
        for(bearing in listOf(0.0,90.0,180.0,270.0,315.0)){
            val b=SurveyGeometry.forward(a,100.0,bearing)
            val r=SurveyGeometry.inverse(a,b)
            assertEquals(100.0,r.distanceM,1e-8)
            assertEquals(bearing,r.bearingDeg!!,1e-8)
        }
        assertNull(SurveyGeometry.inverse(a,a).bearingDeg)
    }
    @Test fun bearingsStayBelow360() {   // review 2026-11-28: tiny negative remainders used to give 360.0
        val b=SurveyGeometry.reconstructBearings(0.0,doubleArrayOf(90.0,180.00000000000003,90.0),true)
        assertTrue(b.all{it>=0.0&&it<360.0})
        val r=SurveyGeometry.inverse(SurveyPoint2D(0.0,0.0),SurveyPoint2D(-1e-17,1.0)).bearingDeg!!
        assertTrue("$r",r>=0.0&&r<360.0)
        assertEquals(315.0,SurveyGeometry.inverse(SurveyPoint2D(0.0,0.0),SurveyGeometry.forward(SurveyPoint2D(0.0,0.0),10.0,-45.0)).bearingDeg!!,1e-9)
    }
    @Test fun polygonBearings() {
        val angles=doubleArrayOf(90.0,90.0,90.0,90.0)
        assertArrayEquals(doubleArrayOf(0.0,90.0,180.0,270.0),SurveyGeometry.reconstructBearings(0.0,angles,true),1e-12)
        assertArrayEquals(doubleArrayOf(0.0,270.0,180.0,90.0),SurveyGeometry.reconstructBearings(0.0,angles,false),1e-12)
    }
    @Test fun reflexAngle() {
        val angles=doubleArrayOf(90.0,90.0,270.0,90.0,90.0,90.0)
        assertArrayEquals(doubleArrayOf(0.0,90.0,0.0,90.0,180.0,270.0),SurveyGeometry.reconstructBearings(0.0,angles,true),1e-12)
    }
    @Test fun areaAtLargeGridOffsets() {
        val o=SurveyPoint2D(500000.0,4500000.0)
        val v=listOf(o,SurveyPoint2D(o.eastM+10,o.northM),SurveyPoint2D(o.eastM+10,o.northM+20),SurveyPoint2D(o.eastM,o.northM+20))
        val a=SurveyGeometry.polygon(v+o)
        assertEquals(200.0,a.areaM2,1e-12)
        assertEquals(60.0,a.perimeterM,1e-12)
        assertEquals(-200.0,SurveyGeometry.polygon(v.reversed()).signedAreaM2,1e-12)
    }
    @Test fun slopeReductions() {
        val s=SurveyGeometry.slopeFromRise(5.0,-3.0)
        assertEquals(4.0,s.horizontalM,1e-12);assertEquals(-3.0,s.riseM,1e-12)
        val z=SurveyGeometry.slopeFromZenithAngle(10.0,60.0)
        assertEquals(5.0,z.riseM,1e-12)
        assertEquals(kotlin.math.sqrt(75.0),z.horizontalM,1e-12)
        assertEquals(0.0,SurveyGeometry.slopeFromElevationAngle(10.0,-90.0).horizontalM,0.0)
        assertTrue(runCatching{SurveyGeometry.slopeFromRise(1.0,2.0)}.isFailure)
    }
}
