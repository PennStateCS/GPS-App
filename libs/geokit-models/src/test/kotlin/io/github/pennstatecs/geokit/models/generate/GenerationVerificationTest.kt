package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.optimize.MeshCleanup
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

class GenerationVerificationTest {
    private fun iae(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    private fun closed(m:TriangleMesh)=MeshMeasurements.topology(m,0.0).closedOrientedEdges

    /** Every triangle's normal points away from [inside] (valid for star-shaped convex solids). */
    private fun outward(m:TriangleMesh,inside:MeshPoint){
        for(i in 0 until m.triangleCount){val t=m.triangle(i);assertTrue("tri $i",t.normal()!!.dot(t.centroid()-inside)>0)}
    }

    @Test fun cylinderMatchesFacetedAnalyticFormulas(){
        val r=Random(2);var maxRel=0.0
        repeat(300){
            val start=MeshPoint(r.nextGaussian()*1e3,r.nextGaussian()*1e3,r.nextGaussian()*10)+MeshPoint(4.5e5,5.1e6,0.0)*(it%2).toDouble()
            val axis=when(it%5){0->MeshPoint(0.0,0.0,1.0);1->MeshPoint(0.0,0.0,-1.0);2->MeshPoint(1.0,0.0,0.0);else->MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())}
            val len=0.5+r.nextDouble()*20;val rad=0.01+r.nextDouble()*2;val n=3+r.nextInt(64)
            val end=start+axis.unit()*len
            val m=MeshGeneration.cylinder(start,end,rad,n,true)
            val vol=n/2.0*rad*rad*sin(2*PI/n)*len
            val area=n*2*rad*sin(PI/n)*len+2*(n/2.0*rad*rad*sin(2*PI/n))
            val gotV=MeshMeasurements.signedShellVolume(m)!!
            val rel=max(abs(gotV-vol)/vol,abs(MeshMeasurements.surfaceArea(m)-area)/area)
            maxRel=max(maxRel,rel)
            // Vertices are stored in absolute coordinates: rounding is ulp(|coordinate|) per vertex, so the
            // tolerance scales with ulp(max |coordinate|) relative to the smallest dimension.
            val mag=maxOf(abs(start.x),abs(start.y),abs(start.z),abs(end.x),abs(end.y),abs(end.z))
            val tol=1e-12+64*Math.ulp(mag)/min(rad,len)
            assertTrue("rel $rel tol $tol case $it",rel<=tol)
            assertTrue(closed(m));outward(m,start*0.5+end*0.5)
            val open=MeshGeneration.cylinder(start,end,rad,n,false)
            assertEquals(2*n,MeshMeasurements.topology(open,0.0).boundaryEdges)
            assertNull(MeshMeasurements.signedShellVolume(open))
        }
        println("VERIFY cylinder vs faceted analytic n=300 maxRel=$maxRel")
        iae{MeshGeneration.cylinder(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,0.0),1.0,8,true)}
        iae{MeshGeneration.cylinder(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,1.0),0.0,8,true)}
        iae{MeshGeneration.cylinder(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,1.0),1.0,2,true)}
    }

    @Test fun pipeRouteIsIndependentSegmentsNotAWatertightNetwork(){
        val pts=listOf(MeshPoint(0.0,0.0,0.0),MeshPoint(10.0,0.0,0.0),MeshPoint(10.0,10.0,0.0),MeshPoint(10.0,10.0,5.0))
        val m=MeshGeneration.pipeRoute(pts,0.5,12,true,1000,1000)
        val comps=MeshCleanup.vertexConnectedComponents(m).toSet()
        assertEquals(3,comps.size) // one per segment, not joined
        // Each segment is closed, so the algebraic volume is the sum including joint overlaps.
        val each=12/2.0*0.25*sin(2*PI/12)
        assertEquals(each*(10+10+5),MeshMeasurements.signedShellVolume(m)!!,1e-9)
        // Uncapped route is open at every joint.
        val open=MeshGeneration.pipeRoute(pts,0.5,12,false,1000,1000)
        assertEquals(3*2*12,MeshMeasurements.topology(open,0.0).boundaryEdges)
        iae{MeshGeneration.pipeRoute(pts,0.5,12,true,10,1000)}
        iae{MeshGeneration.pipeRoute(listOf(pts[0]),0.5,12,true,1000,1000)}
        iae{MeshGeneration.pipeRoute(listOf(pts[0],pts[0]),0.5,12,true,1000,1000)}
    }

    @Test fun convexExtrusionVolumeAreaAndWinding(){
        val r=Random(5)
        repeat(200){
            val n=3+r.nextInt(40);val rad=1+r.nextDouble()*50;val z=r.nextGaussian()*100
            val c=MeshPoint(r.nextGaussian()*1e3,r.nextGaussian()*1e3,0.0)+MeshPoint(6e6,6e6,0.0)*(it%2).toDouble()
            val angles=(0 until n).map{k->2*PI*k/n+r.nextDouble()*0.5*PI/n}
            var poly=angles.map{a->MeshPoint(c.x+rad*cos(a),c.y+rad*sin(a),z)}
            if(it%2==0)poly=poly.reversed()
            var shoelace=0.0
            for(i in poly.indices){val p=poly[i]-c;val q=poly[(i+1)%n]-c;shoelace+=p.x*q.y-p.y*q.x}
            val area=abs(shoelace)/2;val h=0.1+r.nextDouble()*10
            val m=MeshGeneration.extrudeConvex(poly,h)
            assertEquals(area*h,MeshMeasurements.signedShellVolume(m)!!,1e-9*area*h)
            var perim=0.0;for(i in poly.indices)perim+=(poly[(i+1)%n]-poly[i]).norm()
            assertEquals(2*area+perim*h,MeshMeasurements.surfaceArea(m),1e-9*(2*area+perim*h))
            assertTrue(closed(m));outward(m,MeshPoint(c.x,c.y,z+h/2))
        }
        val sq=listOf(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,0.0,0.0),MeshPoint(1.0,1.0,0.0),MeshPoint(0.0,1.0,0.0))
        iae{MeshGeneration.extrudeConvex(listOf(sq[0],sq[1],MeshPoint(.5,.2,0.0),sq[2],sq[3]),1.0)} // concave
        iae{MeshGeneration.extrudeConvex(listOf(sq[0],MeshPoint(.5,0.0,0.0),sq[1],sq[2],sq[3]),1.0)} // collinear
        iae{MeshGeneration.extrudeConvex(listOf(sq[0],sq[2],sq[1],sq[3]),1.0)} // self-intersecting order
        iae{MeshGeneration.extrudeConvex(listOf(sq[0],sq[1],MeshPoint(1.0,1.0,0.1),sq[3]),1.0)} // non-planar
        iae{MeshGeneration.extrudeConvex(sq+sq[0],1.0)} // repeated closing point
        iae{MeshGeneration.extrudeConvex(sq,0.0)}
        // Star polygon passes local-turn checks but is rejected.
        val star=(0 until 5).map{k->val a=4*PI*k/5;MeshPoint(cos(a),sin(a),0.0)}
        iae{MeshGeneration.extrudeConvex(star,1.0)}
    }

    @Test fun ellipsoidConvergesToAnalyticVolumeAndArea(){
        val a=3.0;val b=2.0;val c=1.0
        // Knud Thomsen area approximation (p=1.6075, rel. err <= 1.061%) is only used as a loose check.
        val p=1.6075;val approxArea=4*PI*(((a*b).pow(p)+(a*c).pow(p)+(b*c).pow(p))/3).pow(1/p)
        val rot=run{val t=0.7;doubleArrayOf(cos(t),-sin(t),0.0,sin(t),cos(t),0.0,0.0,0.0,1.0)}
        var prevErr=Double.MAX_VALUE
        for(seg in listOf(16,64,256)){
            val m=EllipsoidGeometry.generate(MeshPoint(5e5,5e6,100.0),MeshPoint(a,b,c),rot,seg,seg/2)
            assertTrue(closed(m));outward(m,MeshPoint(5e5,5e6,100.0))
            val err=abs(MeshMeasurements.signedShellVolume(m)!!-4.0/3*PI*a*b*c)/(4.0/3*PI*a*b*c)
            assertTrue(err<prevErr);prevErr=err
            if(seg==256){assertTrue("vol err $err",err<1e-3);assertEquals(approxArea,MeshMeasurements.surfaceArea(m),0.0125*approxArea)}
        }
        // Reflected axes keep outward winding.
        val reflect=doubleArrayOf(-1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)
        assertTrue(MeshMeasurements.signedShellVolume(EllipsoidGeometry.generate(MeshPoint(0.0,0.0,0.0),MeshPoint(a,b,c),reflect,12,6))!!>0)
        iae{EllipsoidGeometry.generate(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,1.0,1.0),rot,8,4)}
        iae{EllipsoidGeometry.generate(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,1.0),doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,2.0),8,4)}
    }

    @Test fun boxCombineOverlayAndFan(){
        val box=MeshGeneration.box(MeshBox(MeshPoint(1.0,2.0,3.0),MeshPoint(2.0,4.0,7.0)))
        outward(box,MeshPoint(1.5,3.0,5.0))
        iae{MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,0.0,1.0)))}
        val combined=MeshGeneration.combine(listOf(box,box),16,24)
        assertEquals(16,combined.vertexCount);assertEquals(2*MeshMeasurements.signedShellVolume(box)!!,MeshMeasurements.signedShellVolume(combined)!!,1e-12)
        iae{MeshGeneration.combine(listOf(box,box),15,24)};iae{MeshGeneration.combine(listOf(box,box),16,23)}
        // Overlay box: legacy inward winding, explicitly documented.
        val ov=OverlayGeometry.box(0f,1f,0f,2f,0f,3f)
        assertEquals(-6.0,MeshMeasurements.signedShellVolume(ov)!!,1e-12)
        assertEquals(12,OverlayGeometry.box(0f,1f,0f,0f,0f,3f).triangleCount) // zero extent allowed (flat)
        iae{OverlayGeometry.box(1f,0f,0f,1f,0f,1f)}
        val q=OverlayGeometry.quad(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,0.0,0.0),MeshPoint(1.0,1.0,0.0),MeshPoint(0.0,1.0,0.0))
        assertEquals(1.0,MeshMeasurements.surfaceArea(q),0.0)
        assertTrue(q.triangle(0).normal()!!.z>0&&q.triangle(1).normal()!!.z>0)
        // Fan: n boundary vertices after the centre (vertex 0); all indices in 0..n; CCW boundary => +z faces.
        for(n in listOf(3,4,17,65535)){
            val out=ShortArray(3*n);assertEquals(3*n,ConvexFan.buildFanIndices(n,out))
            val idx=out.map{it.toInt() and 0xFFFF}
            assertTrue(idx.all{it in 0..n});assertEquals(n,idx.toSet().size-1)
            if(n<100){
                val v=DoubleArray(3*(n+1));for(k in 1..n){val a=2*PI*(k-1)/n;v[3*k]=cos(a);v[3*k+1]=sin(a)}
                val m=TriangleMesh(v,idx.toIntArray())
                for(i in 0 until m.triangleCount)assertTrue(m.triangle(i).normal()!!.z>0)
                assertEquals(n/2.0*sin(2*PI/n),MeshMeasurements.surfaceArea(m),1e-12)
            }
        }
        assertEquals(0,ConvexFan.buildFanIndices(2,ShortArray(0)))
        iae{ConvexFan.buildFanIndices(5,ShortArray(14))};iae{ConvexFan.buildFanIndices(65536,ShortArray(3*65536))}
    }
}
