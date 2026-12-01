package io.github.pennstatecs.geokit.ar.calibration

import org.junit.Assert.*
import org.junit.Test

class HorizontalControlCoverageTest {
    private fun p(e:Double,n:Double,u:Double=0.0)=CalibrationPoint(e,n,u)
    private val square=listOf(p(0.0,0.0),p(10.0,0.0),p(10.0,10.0),p(0.0,10.0))

    @Test fun countsOnlyExteriorPointsIncludingBeyondEdges() {
        val checks=listOf(p(5.0,5.0),p(0.0,0.0),p(5.0,0.0),p(10.0,5.0),
            p(0.0,10.0),p(-1.0,5.0),p(11.0,5.0),p(5.0,-1.0),p(5.0,11.0))
        assertEquals(4,HorizontalControlCoverage.outsideCount(square,checks))
        assertEquals(4,HorizontalControlCoverage.outsideCount(square.reversed()+square[0],checks))
    }

    @Test fun boundingBoxIsNotMistakenForTriangularCoverage() {
        val triangle=listOf(p(0.0,0.0),p(10.0,0.0),p(0.0,10.0))
        assertEquals(1,HorizontalControlCoverage.outsideCount(triangle,
            listOf(p(9.0,9.0),p(5.0,5.0),p(2.0,3.0))))
    }

    @Test fun degenerateNetworkHasNoPolygon() {
        val checks=listOf(p(5.0,1.0))
        assertNull(HorizontalControlCoverage.outsideCount(square.take(2),checks))
        assertNull(HorizontalControlCoverage.outsideCount(listOf(p(0.0,0.0),p(5.0,5.0),p(10.0,10.0)),checks))
        assertNull(HorizontalControlCoverage.outsideCount(List(4){p(1.0,1.0)},checks))
    }

    @Test fun largeOffsetsAndVerticalCoordinatesDoNotChangeHorizontalCoverage() {
        fun shift(q:CalibrationPoint)=p(q.eastM+500000.0,q.northM+4500000.0,1000.0)
        val checks=listOf(p(5.0,5.0),p(10.0,5.0),p(12.0,3.0))
        assertEquals(1,HorizontalControlCoverage.outsideCount(square.map(::shift),checks.map(::shift)))
    }

    @Test fun hullMatchesIndependentHalfPlaneReference() {
        // Regular integer-coordinate octagon: compare a grid against independent inequalities.
        val octagon=listOf(p(2.0,0.0),p(8.0,0.0),p(10.0,2.0),p(10.0,8.0),
            p(8.0,10.0),p(2.0,10.0),p(0.0,8.0),p(0.0,2.0))
        for (x in -2..12) for (y in -2..12) {
            val inside=x in 0..10 && y in 0..10 && x+y>=2 && x+y<=18 &&
                x-y<=8 && y-x<=8
            assertEquals("($x,$y)",if(inside)0 else 1,
                HorizontalControlCoverage.outsideCount(octagon,listOf(p(x.toDouble(),y.toDouble()))))
        }
    }
}
