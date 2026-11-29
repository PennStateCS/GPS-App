package io.github.pennstatecs.geokit.models.terrain

import io.github.pennstatecs.geokit.models.analysis.ModelDeviation
import io.github.pennstatecs.geokit.models.analysis.SurveyCheckPoint
import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

class TerrainVerificationTest {
    private val offsets=listOf(0.0 to 0.0,4.5e5 to 5.1e6,6e6 to 6e6)

    /** Height field z = f(x, y) on an n x n grid of cell size h, origin (e0, n0). */
    private fun field(n:Int,h:Double,e0:Double,n0:Double,f:(Double,Double)->Double):TriangleMesh{
        val v=DoubleArray((n+1)*(n+1)*3)
        for(j in 0..n)for(i in 0..n){val k=j*(n+1)+i;val x=i*h;val y=j*h
            v[3*k]=e0+x;v[3*k+1]=n0+y;v[3*k+2]=f(x,y)}
        val idx=IntArray(n*n*6);var p=0
        for(j in 0 until n)for(i in 0 until n){val a=j*(n+1)+i;val b=a+1;val c=a+n+1;val d=c+1
            idx[p++]=a;idx[p++]=b;idx[p++]=d;idx[p++]=a;idx[p++]=d;idx[p++]=c}
        return TriangleMesh(v,idx)
    }

    /** Independent per-triangle integral of max(0, f) for linear f with vertex values (closed form). */
    private fun positivePart(area:Double,f1:Double,f2:Double,f3:Double):Double{
        val s=doubleArrayOf(f1,f2,f3).sorted()
        val (a,b,c)=s
        return when{
            a>=0->area*(a+b+c)/3
            c<=0->0.0
            b<=0->area*c*c*c/(3*(c-a)*(c-b))
            else->{val p=-a;area*(a+b+c)/3+area*p*p*p/(3*(p+b)*(p+c))}
        }
    }
    private fun reference(m:TriangleMesh,h0:Double):DoubleArray{
        var cut=0.0;var fill=0.0
        for(i in 0 until m.triangleCount){val t=m.triangle(i)
            val area=abs((t.b.x-t.a.x)*(t.c.y-t.a.y)-(t.b.y-t.a.y)*(t.c.x-t.a.x))/2
            cut+=positivePart(area,t.a.z-h0,t.b.z-h0,t.c.z-h0)
            fill+=positivePart(area,h0-t.a.z,h0-t.b.z,h0-t.c.z)}
        return doubleArrayOf(cut,fill)
    }

    @Test fun pyramidCutFillAnalytic(){
        for((e0,n0) in offsets){
            val H=6.0
            val apex=MeshPoint(e0,n0,H)
            val c=listOf(MeshPoint(e0-1,n0-1,0.0),MeshPoint(e0+1,n0-1,0.0),MeshPoint(e0+1,n0+1,0.0),MeshPoint(e0-1,n0+1,0.0))
            val v=(c+apex).flatMap{listOf(it.x,it.y,it.z)}.toDoubleArray()
            val m=TriangleMesh(v,intArrayOf(0,1,4,1,2,4,2,3,4,3,0,4))
            for(h0 in listOf(-2.0,0.0,1.5,3.0,6.0,7.0)){
                val e=Earthwork.againstElevation(m,h0)
                val k=((H-h0)/H).coerceIn(0.0,1.0)
                val cut=if(h0<0)4*H/3-4*h0 else 4*H/3*k.pow(3)
                val fill=if(h0<=0)0.0 else if(h0>=H)4*h0-4*H/3 else 4*h0-(4*H/3-4*H/3*k.pow(3))
                assertEquals("cut h0=$h0 at $e0",cut,e.cutM3,1e-9*max(1.0,cut))
                assertEquals("fill h0=$h0 at $e0",fill,e.fillM3,1e-9*max(1.0,fill))
                assertEquals(4.0,e.projectedAreaM2,1e-9)
            }
        }
    }

    @Test fun paraboloidAgainstIndependentDiscreteIntegral(){
        var maxRel=0.0;var cases=0
        for((e0,n0) in offsets)for(n in listOf(8,31)){
            val m=field(n,10.0/n,e0,n0){x,y->((x-5)*(x-5)+(y-4)*(y-4))/5+100}
            for(h0 in listOf(99.0,100.0,101.3,103.7,110.0,200.0)){
                val e=Earthwork.againstElevation(m,h0);val (cut,fill)=reference(m,h0).toList()
                val rel=max(abs(e.cutM3-cut),abs(e.fillM3-fill))/max(1.0,cut+fill)
                maxRel=max(maxRel,rel);cases++
                assertTrue("rel $rel",rel<=1e-10)
                assertEquals(100.0,TerrainMeasurements.projectedAreaM2(m),1e-9)
                assertEquals(100.0,e.projectedAreaM2,1e-9)
                // Net = integral of (z - h0) = mean height relation, independent of clipping.
                assertEquals(cut-fill,e.netM3,1e-9*max(1.0,cut+fill))
            }
        }
        println("VERIFY earthwork paraboloid cases=$cases maxRel=$maxRel")
    }

    @Test fun planeElevationSlopeAspectAndResiduals(){
        val r=Random(3)
        for((e0,n0) in offsets){
            val a=0.3;val b=-0.4;val c=250.0
            val m=field(20,5.0,e0,n0){x,y->a*x+b*y+c}
            val s=TerrainSurface(m,4)
            val slope=Math.toDegrees(atan(hypot(a,b)))
            val aspect=(Math.toDegrees(atan2(-a,-b))+360)%360
            var maxErr=0.0
            repeat(2000){
                val x=r.nextDouble()*100;val y=r.nextDouble()*100
                val q=s.elevation(e0+x,n0+y,true)!!
                maxErr=max(maxErr,abs(q.elevationM-(a*x+b*y+c)))
                assertEquals(slope,q.slopeDeg,1e-9);assertEquals(aspect,q.downhillAspectDeg!!,1e-9)
            }
            assertTrue("elevation err $maxErr at $e0",maxErr<=1e-9)
            assertNull(s.elevation(e0-1,n0,true));assertNull(s.elevation(e0+100.000001,n0,false))
            // Boundary points (on the outer edge and exact vertices) still sample.
            assertNotNull(s.elevation(e0,n0,true));assertNotNull(s.elevation(e0+100,n0+100,true))
            // Residuals: check points dz above the plane; vertical residual = dz, nearest = dz*cos(slope).
            val dz=doubleArrayOf(0.1,-0.2,0.05,0.3)
            val pts=dz.mapIndexed{i,d->val x=10.0+20*i;val y=30.0+5*i;SurveyCheckPoint("p$i",MeshPoint(e0+x,n0+y,a*x+b*y+c+d))}+
                SurveyCheckPoint("off",MeshPoint(e0+500,n0,0.0))
            val v=ModelDeviation.vertical(s,pts,true)
            assertEquals(4,v.matchedCount);assertEquals(1,v.unmatchedCount)
            assertEquals(dz.average(),v.meanVerticalM!!,1e-9)
            assertEquals(sqrt(dz.sumOf{it*it}/4),v.verticalRmsM!!,1e-9)
            assertEquals(0.0,v.horizontalRmsM!!,1e-9)
            val near=ModelDeviation.nearest(MeshSpatialIndex(m,4),pts,10.0)
            val cosS=1/sqrt(1+a*a+b*b)
            assertEquals(sqrt(dz.sumOf{(it*cosS).pow(2)}/4),near.distanceRmsM!!,1e-9)
            assertEquals(sqrt(dz.sumOf{(it*cosS*cosS).pow(2)}/4),near.verticalRmsM!!,1e-9)
            assertEquals(sqrt(dz.sumOf{(it*cosS*sqrt(1-cosS*cosS)).pow(2)}/4),near.horizontalRmsM!!,1e-9)
        }
    }

    @Test fun stackedSurfacesHighestLowestAndProfiles(){
        val lower=field(4,1.0,0.0,0.0){_,_->0.0};val upper=field(4,1.0,0.0,0.0){_,_->10.0}
        val m=MeshGeneration.combine(listOf(lower,upper),100,100)
        val s=TerrainSurface(m,2)
        assertEquals(10.0,s.elevation(1.3,2.7,true)!!.elevationM,0.0)
        assertEquals(0.0,s.elevation(1.3,2.7,false)!!.elevationM,0.0)
        val hits=s.intersections(1.3,2.7,10)
        // Hit points are origin + distance x direction, so heights carry ulp(relief)-level rounding.
        assertEquals(2,hits.size);assertEquals(10.0,hits[0].elevationM,1e-12);assertEquals(0.0,hits[1].elevationM,1e-12)
        assertNull(s.elevation(1.3,2.7,true)!!.downhillAspectDeg)
        // On a shared diagonal both triangles of each surface are reported (no deduplication).
        assertEquals(4,s.intersections(1.5,1.5,10).size)
        assertTrue(runCatching{s.intersections(1.5,1.5,3)}.exceptionOrNull() is IllegalArgumentException)
        val p=s.profile(0.0,0.0,4.0,0.0,5,false)
        assertEquals(listOf(0.0,1.0,2.0,3.0,4.0),p.map{it.stationM})
        assertTrue(p.all{it.surface!!.elevationM==0.0})
        // Gap: profile across a hole keeps null samples.
        val holed=TriangleMesh(lower.vertices(),lower.indices().filterIndexed{i,_->i/6!=5}.toIntArray())
        val gp=TerrainSurface(holed,2).profile(0.0,1.5,4.0,1.5,9,true)
        assertTrue(gp.any{it.surface==null});assertTrue(gp.count{it.surface!=null}>=6)
    }

    @Test fun contoursOfInclinedPlaneStitchIntoAnalyticLines(){
        for((e0,n0) in offsets){
            val m=field(10,1.0,e0,n0){x,_->2*x}
            val cs=TerrainSections.contours(m,doubleArrayOf(3.0,7.25,13.0),0.0,10_000)
            for(c in cs){
                val total=c.section.segments.sumOf{it.length}
                assertEquals(10.0,total,1e-9) // line x = level/2 across the full 10 m extent
                for(seg in c.section.segments){assertEquals(c.elevationM,seg.start.z,1e-9);assertEquals(e0+c.elevationM/2,seg.start.x,1e-9)}
                val st=SectionStitching.stitch(c.section,1e-9,10_000)
                assertEquals(1,st.paths.size);assertEquals(10.0,st.paths[0].length,1e-9);assertFalse(st.paths[0].closed)
            }
            // Contour exactly through vertex rows: edges on the plane are reported once per adjacent triangle.
            val onEdges=TerrainSections.contour(m,4.0,0.0,10_000)
            val st=SectionStitching.stitch(onEdges.section,0.0,10_000)
            assertTrue(st.duplicateSegments>0);assertEquals(10.0,st.paths.sumOf{it.length},1e-9)
            assertTrue(runCatching{TerrainSections.contours(m,doubleArrayOf(3.0,7.25),0.0,15)}.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching{TerrainSections.contours(m,doubleArrayOf(7.0,3.0),0.0,100)}.exceptionOrNull() is IllegalArgumentException)
        }
        // Closed contour around a cone apex.
        val cone=field(20,1.0,0.0,0.0){x,y->10-hypot(x-10,y-10)}
        val ring=SectionStitching.stitch(TerrainSections.contour(cone,5.5,0.0,10_000).section,1e-9,100_000)
        assertEquals(1,ring.paths.size);assertTrue(ring.paths[0].closed)
        assertEquals(2*PI*4.5,ring.paths[0].length,0.5) // faceted circle of radius 4.5
        // Flat terrain at the contour level: coplanar faces counted, no invented lines.
        val flat=TerrainSections.contour(field(3,1.0,0.0,0.0){_,_->5.0},5.0,0.0,100)
        assertEquals(18,flat.section.coplanarTriangles);assertTrue(flat.section.segments.isEmpty())
    }

    @Test fun crossSectionAlongInclinedPlane(){
        for((e0,n0) in offsets){
            val m=field(10,1.0,e0,n0){x,y->x+2*y}
            val xs=TerrainSections.crossSection(m,e0+1.0,n0+1.0,e0+8.0,n0+5.0,0.0,10_000)
            val len=hypot(7.0,4.0);assertEquals(len,xs.lengthM,1e-12)
            // Station coverage equals the baseline length (no gaps on a continuous surface).
            var covered=0.0;var last=0.0
            for(seg in xs.segments.sortedBy{it.startStationM}){
                if(seg.endStationM>last){covered+=seg.endStationM-max(last,seg.startStationM);last=seg.endStationM}
                fun z(s:Double)=(1+7*s/len)+2*(1+4*s/len)
                assertEquals(z(seg.startStationM),seg.startElevationM,1e-9);assertEquals(z(seg.endStationM),seg.endElevationM,1e-9)
            }
            assertEquals(len,covered,1e-9)
        }
    }

    @Test fun clippingConservesAreaAndWinding(){
        val r=Random(17);var maxRel=0.0
        repeat(5000){
            fun rp()=MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*10.0+MeshPoint(6e6,0.0,0.0)*(it%2).toDouble()
            val t=MeshTriangle(rp(),rp(),rp())
            val plane=MeshPlane(t.centroid()+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian()),MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian()))
            fun area(p:List<MeshPoint>):Double{var s=MeshPoint(0.0,0.0,0.0);for(i in 1 until p.size-1)s=s+(p[i]-p[0]).cross(p[i+1]-p[0]);return s.norm()/2}
            val pos=TriangleClipping.clip(t,plane,true);val neg=TriangleClipping.clip(t,plane,false)
            val total=(if(pos.size>=3)area(pos) else 0.0)+(if(neg.size>=3)area(neg) else 0.0)
            val rel=abs(total-t.area())/t.area();maxRel=max(maxRel,rel)
            // Half the cases sit at a 6e6 m offset: coordinate rounding ulp(6e6) ~ 9.3e-10 m on ~10 m triangles.
            val mag=maxOf(abs(t.a.x),abs(t.b.x),abs(t.c.x),1.0)
            val perimeter=(t.b-t.a).norm()+(t.c-t.b).norm()+(t.a-t.c).norm()
            val tol=1e-12+16*Math.ulp(mag)*perimeter/t.area()
            assertTrue("rel $rel tol $tol",rel<tol)
            if(pos.size>=3){var s=MeshPoint(0.0,0.0,0.0);for(i in 1 until pos.size-1)s=s+(pos[i]-pos[0]).cross(pos[i+1]-pos[0])
                assertTrue(s.dot(t.normal()!!)>0)}
        }
        println("VERIFY clipping area conservation n=5000 maxRel=$maxRel")
    }
}
