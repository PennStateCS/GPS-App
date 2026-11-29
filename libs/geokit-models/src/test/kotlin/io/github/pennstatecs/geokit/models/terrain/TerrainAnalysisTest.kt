package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import io.github.pennstatecs.geokit.models.analysis.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class TerrainAnalysisTest {
    // z = x, downhill west; upper copy shifted by 5m.
    private fun mesh()=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,10.0,0.0,10.0,0.0,10.0,0.0,
        0.0,0.0,5.0,10.0,0.0,15.0,0.0,10.0,5.0),intArrayOf(0,1,2,3,5,4))
    @Test fun stackedSurfacesAndSlope(){
        val m=mesh();val s=TerrainSurface(m,1)
        val hits=s.intersections(2.0,2.0,10)
        assertEquals(2,hits.size)
        assertEquals(7.0,hits[0].elevationM,1e-12)
        assertEquals(2.0,hits[1].elevationM,1e-12)
        assertEquals(45.0,hits[0].slopeDeg,1e-12)
        assertEquals(270.0,hits[0].downhillAspectDeg!!,1e-12)
        assertEquals(7.0,s.elevation(2.0,2.0,true)!!.elevationM,1e-12)
        assertEquals(2.0,s.elevation(2.0,2.0,false)!!.elevationM,1e-12)
        assertNull(s.elevation(9.0,9.0,true))
        assertEquals(100.0,TerrainMeasurements.projectedAreaM2(m),1e-12)
        assertTrue(runCatching{s.intersections(2.0,2.0,1)}.isFailure)
    }
    @Test fun sampledProfilePreservesMisses(){
        val s=TerrainSurface(mesh(),2)
        val profile=s.profile(0.0,2.0,10.0,2.0,6,false)
        assertEquals(0.0,profile.first().stationM,0.0)
        assertEquals(10.0,profile.last().stationM,0.0)
        assertEquals(4.0,profile[2].surface!!.elevationM,1e-12)
        assertNull(profile.last().surface)
    }
    @Test fun residualStatisticsAndUnmatched(){
        val m=mesh();val s=TerrainSurface(m,1)
        val checks=listOf(SurveyCheckPoint("a",MeshPoint(2.0,2.0,3.0)),
            SurveyCheckPoint("b",MeshPoint(2.0,2.0,0.0)),
            SurveyCheckPoint("c",MeshPoint(99.0,99.0,0.0)))
        val report=ModelDeviation.vertical(s,checks,false)
        assertEquals(2,report.matchedCount);assertEquals(1,report.unmatchedCount)
        assertEquals(-.5,report.meanVerticalM!!,1e-12)
        assertEquals(sqrt(2.5),report.verticalRmsM!!,1e-12)
        assertEquals(0.0,report.horizontalRmsM!!,1e-12)
        assertEquals(2.0,report.maxDistanceM!!,1e-12)
        val nearest=ModelDeviation.nearest(MeshSpatialIndex(m,1),checks.take(1),10.0)
        assertEquals(sqrt(.5),nearest.distanceRmsM!!,1e-12)
        val none=ModelDeviation.nearest(MeshSpatialIndex(m,1),checks.takeLast(1),1.0)
        assertEquals(0,none.matchedCount);assertNull(none.distanceRmsM)
    }
    @Test fun horizontalAndVerticalFaces(){
        val flat=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),intArrayOf(0,1,2))
        val s=TerrainSurface(flat,1).elevation(.2,.2,true)!!
        assertEquals(0.0,s.slopeDeg,0.0);assertNull(s.downhillAspectDeg)
        val wall=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0),intArrayOf(0,1,2))
        assertNull(TerrainSurface(wall,1).elevation(0.0,.2,true))
    }
}
