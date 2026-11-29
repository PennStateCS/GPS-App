package io.github.pennstatecs.geokit.survey
import org.junit.Assert.*
import org.junit.Test

class TraditionalSurveyTest {
    private val origin=SurveyPoint2D(0.0,0.0)
    @Test fun closedRectangle() {
        val legs=listOf(TraverseLeg(100.0,0.0),TraverseLeg(50.0,90.0),TraverseLeg(100.0,180.0),TraverseLeg(50.0,270.0))
        assertEquals(0.0,TraverseSurvey.closure(origin,origin,legs).linearMisclosureM,1e-10)
    }
    @Test fun bowditchAndTransit() {
        val legs=listOf(TraverseLeg(100.0,0.0),TraverseLeg(50.0,90.0),TraverseLeg(99.0,180.0),TraverseLeg(48.0,270.0))
        val c=TraverseSurvey.closure(origin,origin,legs)
        assertEquals(2.0,c.eastMisclosureM,1e-10)
        assertEquals(1.0,c.northMisclosureM,1e-10)
        assertEquals(297.0,c.totalLengthM,1e-10)
        val b=TraverseSurvey.adjust(origin,origin,legs,TraverseAdjustmentMethod.BOWDITCH)
        assertEquals(-200.0/297,b.legs[0].eastCorrectionM,1e-10)
        val tr=TraverseSurvey.adjust(origin,origin,legs,TraverseAdjustmentMethod.TRANSIT)
        assertEquals(-100.0/199,tr.legs[0].northCorrectionM,1e-10)
        assertEquals(-100.0/98,tr.legs[1].eastCorrectionM,1e-10)
        for(a in listOf(b,tr)){
            assertEquals(0.0,a.legs.last().endpoint.eastM,1e-10)
            assertEquals(0.0,a.legs.last().endpoint.northM,1e-10)
        }
    }
    @Test fun linkAndUnobservableAxis() {
        val legs=listOf(TraverseLeg(100.0,0.0))
        val end=SurveyPoint2D(1.0,99.0)
        assertEquals(1.0,TraverseSurvey.adjust(origin,end,legs,TraverseAdjustmentMethod.BOWDITCH).legs.last().endpoint.eastM,1e-10)
        assertTrue(runCatching{TraverseSurvey.adjust(origin,end,legs,TraverseAdjustmentMethod.TRANSIT)}.isFailure)
    }
    @Test fun angularClosure() {
        val a=doubleArrayOf(90.0,90.0,90.0,90.04)
        assertEquals(.04,TraverseSurvey.angularMisclosureDeg(a),1e-10)
        assertEquals(360.0,TraverseSurvey.adjustInteriorAngles(a).sum(),1e-10)
    }
    @Test fun differentialLeveling() {
        val sections=listOf(LevelSection(2.0,1.0,100.0),LevelSection(1.5,1.0,300.0))
        val c=DifferentialLeveling.closure(100.0,101.46,sections)
        assertEquals(.04,c.misclosureM,1e-10)
        assertFalse(c.withinTolerance(12.0))
        val a=DifferentialLeveling.adjust(100.0,101.46,sections,LevelAdjustmentMethod.DISTANCE)
        assertEquals(-.01,a.sections[0].correctionM,1e-10)
        assertEquals(-.03,a.sections[1].correctionM,1e-10)
        assertEquals(101.46,a.sections.last().elevationM,1e-10)
        val b=DifferentialLeveling.adjust(100.0,101.46,sections,LevelAdjustmentMethod.EQUAL_SECTIONS)
        assertEquals(-.02,b.sections[0].correctionM,1e-10)
        assertEquals(101.46,b.sections.last().elevationM,1e-10)
    }
    @Test fun invalidInputs() {
        assertTrue(runCatching{TraverseLeg(-1.0,0.0)}.isFailure)
        assertTrue(runCatching{LevelSection(1.0,2.0,0.0)}.isFailure)
        assertTrue(runCatching{TraverseSurvey.closure(origin,origin,emptyList())}.isFailure)
    }
}
