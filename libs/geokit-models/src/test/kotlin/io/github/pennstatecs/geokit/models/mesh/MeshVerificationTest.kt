package io.github.pennstatecs.geokit.models.mesh

import io.github.pennstatecs.geokit.models.generate.MeshGeneration
import io.github.pennstatecs.geokit.models.optimize.MeshCleanup
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

class MeshVerificationTest {
    private fun iae(block:()->Unit)=assertTrue(runCatching(block).exceptionOrNull() is IllegalArgumentException)
    private val offsets=listOf(0.0,1e6,6e6,-6e6)

    @Test fun constructionCopiesAndValidates(){
        val v=doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0);val f=intArrayOf(0,1,2)
        val m=TriangleMesh(v,f)
        v[0]=99.0;f[0]=2
        assertEquals(MeshPoint(0.0,0.0,0.0),m.vertex(0));assertEquals(0,m.indices()[0])
        m.vertices()[0]=5.0;m.indices()[1]=0
        assertEquals(0.0,m.vertex(0).x,0.0);assertEquals(1,m.indices()[1])
        iae{TriangleMesh(doubleArrayOf(0.0,0.0),intArrayOf())}
        iae{TriangleMesh(v,intArrayOf(0,1))}
        iae{TriangleMesh(v,intArrayOf(0,1,3))}
        iae{TriangleMesh(v,intArrayOf(0,-1,2))}
        iae{TriangleMesh(doubleArrayOf(Double.NaN,0.0,0.0),intArrayOf())}
        iae{TriangleMesh(doubleArrayOf(Double.POSITIVE_INFINITY,0.0,0.0),intArrayOf())}
        iae{m.vertex(3)};iae{m.triangle(1)}
        val empty=TriangleMesh(doubleArrayOf(),intArrayOf())
        assertNull(empty.bounds());assertEquals(0.0,MeshMeasurements.surfaceArea(empty),0.0)
        assertNull(MeshMeasurements.surfaceCentroid(empty));assertNull(MeshMeasurements.signedShellVolume(empty))
        // Frame transform rotation copied.
        val rot=doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)
        val t=MeshFrameTransform(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,0.0),1.0,rot)
        rot[0]=-1.0;assertEquals(1.0,t.rotation()[0],0.0)
    }

    @Test fun boxAreaVolumeCentroidAtLargeOffsets(){
        for(o in offsets){
            // Edge lengths exactly representable at the offset (multiples of 1/64 m).
            val lo=MeshPoint(o+0.25,o*0.5-0.5,123.0);val hi=lo+MeshPoint(3.0,4.5,2.25)
            val box=MeshGeneration.box(MeshBox(lo,hi))
            val area=2*(3.0*4.5+4.5*2.25+2.25*3.0)
            assertEquals("area at $o",area,MeshMeasurements.surfaceArea(box),1e-12*area)
            assertEquals("volume at $o",3.0*4.5*2.25,MeshMeasurements.signedShellVolume(box)!!,1e-12*30.375)
            val c=MeshMeasurements.surfaceCentroid(box)!!
            assertEquals(0.0,(c-(lo*0.5+hi*0.5)).norm(),1e-9)
            assertEquals(MeshBox(lo,hi),box.bounds())
            assertTrue(MeshMeasurements.topology(box,0.0).closedOrientedEdges)
            // Reversed winding: negative algebraic volume.
            val idx=box.indices();for(i in idx.indices step 3){val a=idx[i+1];idx[i+1]=idx[i+2];idx[i+2]=a}
            assertEquals(-30.375,MeshMeasurements.signedShellVolume(TriangleMesh(box.vertices(),idx))!!,1e-12*30.375)
        }
    }

    /** Signed shell volume is an algebraic sum: two overlapping closed boxes give the sum, not the
     * union, confirming it must not be presented as a certified solid volume. */
    @Test fun signedShellVolumeIsNotUnionVolume(){
        val a=MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(2.0,2.0,2.0)))
        val b=MeshGeneration.box(MeshBox(MeshPoint(1.0,1.0,1.0),MeshPoint(3.0,3.0,3.0)))
        val both=MeshGeneration.combine(listOf(a,b),100,100)
        assertEquals(16.0,MeshMeasurements.signedShellVolume(both)!!,1e-12) // union would be 15
        // Open mesh: no volume.
        val open=TriangleMesh(a.vertices(),a.indices().copyOf(33))
        assertNull(MeshMeasurements.signedShellVolume(open))
    }

    @Test fun topologyDiagnostics(){
        val tet=doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)
        val closed=intArrayOf(0,2,1,0,1,3,1,2,3,0,3,2)
        val t=MeshMeasurements.topology(TriangleMesh(tet,closed),0.0)
        assertTrue(t.closedOrientedEdges);assertEquals(0,t.boundaryEdges)
        assertEquals(1.0/6,MeshMeasurements.signedShellVolume(TriangleMesh(tet,closed))!!,1e-15)
        val open=MeshMeasurements.topology(TriangleMesh(tet,closed.copyOf(9)),0.0)
        assertEquals(3,open.boundaryEdges);assertFalse(open.closedOrientedEdges)
        val flipped=closed.copyOf();flipped[1]=1;flipped[2]=2
        assertEquals(3,MeshMeasurements.topology(TriangleMesh(tet,flipped),0.0).inconsistentWindingEdges)
        val fin=MeshMeasurements.topology(TriangleMesh(tet+doubleArrayOf(1.0,1.0,1.0),closed+intArrayOf(0,1,4)),0.0)
        assertEquals(1,fin.nonManifoldEdges)
        val deg=MeshMeasurements.topology(TriangleMesh(tet+doubleArrayOf(2.0,0.0,0.0,9.0,9.0,9.0),closed+intArrayOf(0,1,4,2,2,3)),0.0)
        assertEquals(2,deg.degenerateTriangles);assertEquals(1,deg.unusedVertices)
        // Area threshold is absolute.
        assertEquals(3,MeshMeasurements.topology(TriangleMesh(tet,closed),0.5).degenerateTriangles) // 3 faces of area 0.5, one of sqrt(3)/2
        iae{MeshMeasurements.topology(TriangleMesh(tet,closed),-1.0)}
        iae{MeshMeasurements.topology(TriangleMesh(tet,closed),Double.NaN)}
        val comps=MeshCleanup.vertexConnectedComponents(MeshGeneration.combine(listOf(TriangleMesh(tet,closed),TriangleMesh(tet,closed)),99,99))
        assertArrayEquals(intArrayOf(0,0,0,0,1,1,1,1),comps)
    }

    @Test fun cleanupWeldsDuplicatesAndUnused(){
        val v=doubleArrayOf(0.0,0.0,0.0, 1.0,0.0,0.0, 0.0,1.0,0.0, -0.0,0.0,0.0, 1.0,0.0,0.0, 5.0,5.0,5.0, 1e-17,0.0,0.0)
        val f=intArrayOf(0,1,2, 3,4,2, 2,3,4, 0,0,1, 6,1,2)
        val a=MeshCleanup.clean(TriangleMesh(v,f),true,0.0,true,false)
        assertEquals(2,a.weldedVertices) // -0.0 and duplicate (1,0,0); 1e-17 is not welded (exact only)
        assertEquals(1,a.degenerateTrianglesRemoved)
        assertEquals(2,a.duplicateTrianglesRemoved) // 3,4,2 == 0,1,2 after welding; 2,3,4 is a rotation of it
        assertEquals(2,a.mesh.triangleCount) // 0-1-2 and the 1e-17-shifted copy
        val b=MeshCleanup.clean(TriangleMesh(v,f+intArrayOf(0,2,1)),true,0.0,true,true)
        assertEquals(3,b.duplicateTrianglesRemoved) // opposite winding counts as duplicate only on request
        assertEquals(2,MeshCleanup.clean(TriangleMesh(v,f+intArrayOf(0,2,1)),true,0.0,true,false).duplicateTrianglesRemoved)
        assertEquals(1,a.unusedVerticesRemoved)
        // All output indices valid and no unused vertices.
        assertEquals(0,MeshMeasurements.topology(a.mesh,0.0).unusedVertices)
    }

    /** Ericson's Voronoi-region closest point (independent formulation) versus GeoKit. */
    @Test fun closestPointAgainstIndependentReference(){
        val r=Random(42);var maxErr=0.0;var n=0
        for(o in offsets)repeat(2500){
            val c=MeshPoint(o,o*0.3,50.0);val s=listOf(1e-3,1.0,1e3)[it%3]
            fun rp()=c+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*s
            val t=MeshTriangle(rp(),rp(),if(it%50==0)rp().let{_->c}else rp())
            val p=c+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*(3*s)
            val ref=ericson(p,t.a,t.b,t.c)
            val got=t.closestPoint(p)
            val err=abs((got-p).norm()-(ref-p).norm())/s
            maxErr=max(maxErr,err);n++
            assertTrue("err $err at offset $o",err<=1e-7)
        }
        println("VERIFY closestPoint vs Ericson n=$n maxRelErr=$maxErr")
        // Degenerate triangles: collinear and point.
        val a=MeshPoint(0.0,0.0,0.0);val b=MeshPoint(2.0,0.0,0.0)
        assertEquals(MeshPoint(1.0,0.0,0.0),MeshTriangle(a,b,MeshPoint(1.0,0.0,0.0)).closestPoint(MeshPoint(1.0,5.0,0.0)))
        assertEquals(a,MeshTriangle(a,a,a).closestPoint(MeshPoint(3.0,3.0,3.0)))
    }

    private fun ericson(p:MeshPoint,a:MeshPoint,b:MeshPoint,c:MeshPoint):MeshPoint{
        fun d(u:MeshPoint,v:MeshPoint)=u.x*v.x+u.y*v.y+u.z*v.z
        val ab=b-a;val ac=c-a;val ap=p-a
        val d1=d(ab,ap);val d2=d(ac,ap);if(d1<=0&&d2<=0)return a
        val bp=p-b;val d3=d(ab,bp);val d4=d(ac,bp);if(d3>=0&&d4<=d3)return b
        val vc=d1*d4-d3*d2
        if(vc<=0&&d1>=0&&d3<=0){val v=d1/(d1-d3);return a+ab*v}
        val cp=p-c;val d5=d(ab,cp);val d6=d(ac,cp);if(d6>=0&&d5<=d6)return c
        val vb=d5*d2-d1*d6
        if(vb<=0&&d2>=0&&d6<=0){val w=d2/(d2-d6);return a+ac*w}
        val va=d3*d6-d5*d4
        if(va<=0&&(d4-d3)>=0&&(d5-d6)>=0){val w=(d4-d3)/((d4-d3)+(d5-d6));return b+(c-b)*w}
        val den=va+vb+vc
        if(den==0.0){ // degenerate: fall back to the nearest of the three edges
            fun seg(s:MeshPoint,e:MeshPoint):MeshPoint{val q=e-s;val l=d(q,q);if(l==0.0)return s
                return s+q*(d(p-s,q)/l).coerceIn(0.0,1.0)}
            return listOf(seg(a,b),seg(b,c),seg(c,a)).minByOrNull{(it-p).norm()}!!}
        val v=vb/den;val w=vc/den;return a+ab*v+ac*w
    }

    @Test fun barycentricRoundTripAndNormals(){
        val r=Random(8);var maxErr=0.0
        for(o in offsets)repeat(2000){
            val c=MeshPoint(o,-o,7.0);fun rp()=c+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*10.0
            val t=MeshTriangle(rp(),rp(),rp())
            val wb=r.nextDouble();val wc=r.nextDouble()*(1-wb)
            val inPlane=t.a+(t.b-t.a)*wb+(t.c-t.a)*wc
            val n=t.normal()!!
            val q=t.barycentric(inPlane+n*(r.nextGaussian()*5))!!
            maxErr=max(maxErr,max(abs(q.b-wb),abs(q.c-wc)))
            assertEquals(0.0,(q.interpolate(t.a,t.b,t.c)-inPlane).norm(),1e-7)
            assertEquals(1.0,n.norm(),1e-15)
            assertEquals(0.0,n.dot(t.b-t.a)/10,1e-12)
        }
        assertTrue("bary err $maxErr",maxErr<1e-8)
        assertNull(MeshTriangle(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,1.0),MeshPoint(2.0,2.0,2.0)).normal())
        assertNull(MeshTriangle(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,1.0),MeshPoint(2.0,2.0,2.0)).barycentric(MeshPoint(0.0,1.0,0.0)))
    }

    @Test fun extremeAndTinyCoordinatesFailClosedOrStayFinite(){
        val big=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1e200,0.0,0.0,0.0,1e200,0.0),intArrayOf(0,1,2))
        iae{MeshMeasurements.surfaceArea(big)} // area overflows: documented IllegalArgumentException, never Infinity
        val tiny=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1e-150,0.0,0.0,0.0,1e-150,0.0),intArrayOf(0,1,2))
        assertEquals(5e-301,MeshMeasurements.surfaceArea(tiny),1e-315)
        val sub=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1e-170,0.0,0.0,0.0,1e-170,0.0),intArrayOf(0,1,2))
        assertEquals(1,MeshMeasurements.topology(sub,0.0).degenerateTriangles) // product underflows to zero area
        // Regression: a tiny but nondegenerate triangle far (relative to its size) from the query point
        // made barycentric() overflow while scaling and throw, aborting closest-point / nearest queries.
        val t=MeshTriangle(MeshPoint(0.0,0.0,0.0),MeshPoint(1e-300,0.0,0.0),MeshPoint(0.0,1e-300,0.0))
        val p=MeshPoint(1e10,1e10,1e10)
        // At this scale every point of the triangle is equally distant in double precision; the
        // result must lie on the triangle and give the correct distance, not throw.
        val q=t.closestPoint(p)
        assertTrue(q.z==0.0&&q.x>=0&&q.y>=0&&q.x+q.y<=1e-300*(1+1e-15))
        assertEquals((p-MeshPoint(1e-300/2,1e-300/2,0.0)).norm(),(q-p).norm(),0.0)
        assertNull(t.barycentric(p)) // weights are not representable
        assertNotNull(t.barycentric(MeshPoint(1e-301,1e-301,1.0)))
    }

    @Test fun frameTransformsRoundTripAndReflectWinding(){
        val r=Random(4)
        val enu=MeshFrames.westUpNorthToEnu(MeshPoint(1.0,2.0,3.0),MeshFrames.METRES_PER_US_SURVEY_FOOT)
        assertEquals(-1200.0/3937.0,enu.forward(MeshPoint(2.0,2.0,3.0)).x,1e-15) // 1 ft west
        val p=enu.forward(MeshPoint(1.0,3.0,5.0)) // 1 ft up, 2 ft north
        assertEquals(0.0,p.x,0.0);assertEquals(2*1200.0/3937.0,p.y,1e-15);assertEquals(1200.0/3937.0,p.z,1e-15)
        assertFalse(enu.reflected) // west x up = north: right-handed, a proper rotation
        assertFalse(MeshFrames.eastUpSouthToEnu(MeshPoint(0.0,0.0,0.0),1.0).reflected)
        repeat(100){
            val q=MeshPoint(r.nextGaussian()*1e6,r.nextGaussian()*1e6,r.nextGaussian()*1e3)
            assertEquals(0.0,(enu.inverse(enu.forward(q))-q).norm(),1e-9)
        }
        val box=MeshGeneration.box(MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,2.0,3.0)))
        val out=enu.transform(box)
        val v=MeshMeasurements.signedShellVolume(out)!!
        assertTrue(v>0);assertEquals(6.0*(1200.0/3937.0).pow(3),v,1e-12)
        iae{MeshFrameTransform(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,0.0),1.0,doubleArrayOf(1.0,0.1,0.0,0.0,1.0,0.0,0.0,0.0,1.0))}
        iae{MeshFrameTransform(MeshPoint(0.0,0.0,0.0),MeshPoint(0.0,0.0,0.0),0.0,doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0))}
    }
}
