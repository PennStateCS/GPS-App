package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.GeometryFixtures.grid
import io.github.pennstatecs.geokit.models.spatial.GeometryFixtures.soup
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.max

/**
 * BVH versus linear brute force (identical kernel => results must be identical: same triangle,
 * bit-identical distance) and versus an independent 60-digit reference (accuracy).
 * Seeds and counts are fixed; see each test.
 */
class SpatialVerificationTest {
    private fun assertSameHit(msg:String,a:MeshHit?,b:MeshHit?){
        assertEquals(msg,a?.triangleIndex,b?.triangleIndex)
        if(a!=null&&b!=null)assertEquals(msg,a.hit.distance,b.hit.distance,0.0)
    }

    /** Regression: rays aimed at shared vertices/edges. Before the fix the BVH's non-conservative
     * box culling missed hits on node-box faces (27 misses / 94 wrong triangles in 20 000 rays). */
    @Test fun bvhMatchesBruteForceForRaysAimedAtVerticesAndEdges(){
        val r=Random(3)
        var rays=0
        for(trial in 0 until 40){
            val off=if(trial%2==0)0.0 else 3e6
            val m=grid(12,off,off*0.9,trial.toLong())
            val bvh=MeshSpatialIndex(m,1+trial%4)
            repeat(500){
                val tri=m.triangle(r.nextInt(m.triangleCount))
                val target=when(r.nextInt(3)){0->tri.a;1->tri.a+(tri.b-tri.a)*r.nextDouble();else->tri.centroid()}
                val dir=MeshPoint(r.nextGaussian(),r.nextGaussian(),-abs(r.nextGaussian())-0.2)
                val ray=MeshRay(target-dir.unit()*(1+r.nextDouble()*50),dir)
                assertSameHit("trial $trial ray $it",MeshQueries.firstHit(m,ray,Double.POSITIVE_INFINITY),
                    bvh.firstHit(ray,Double.POSITIVE_INFINITY))
                rays++
            }
        }
        assertEquals(20_000,rays)
    }

    /** Regression: a hit exactly at the inclusive maxDistance must be found by the BVH too. */
    @Test fun inclusiveMaxDistanceAgreesWithBruteForce(){
        val r=Random(9);var checked=0
        repeat(2000){
            val m=grid(6,0.0,0.0,it.toLong())
            val bvh=MeshSpatialIndex(m,2)
            val tri=m.triangle(r.nextInt(m.triangleCount))
            val dir=MeshPoint(r.nextGaussian(),r.nextGaussian(),-1.0)
            val ray=MeshRay(tri.a-dir.unit()*7.3,dir)
            val a=MeshQueries.firstHit(m,ray,Double.POSITIVE_INFINITY)?:return@repeat
            assertSameHit("case $it",MeshQueries.firstHit(m,ray,a.hit.distance),bvh.firstHit(ray,a.hit.distance))
            assertNotNull(bvh.firstHit(ray,a.hit.distance))
            checked++
        }
        assertTrue(checked>1500)
    }

    @Test fun randomSoupFirstHitAllHitsNearestAgreeWithBruteForce(){
        val r=Random(77);var rays=0;var hits=0
        for(trial in 0 until 30){
            val centre=when(trial%3){0->MeshPoint(0.0,0.0,0.0);1->MeshPoint(4.2e5,5.1e6,120.0);else->MeshPoint(-6e6,1e6,-3e3)}
            val half=listOf(1e-3,1.0,250.0)[trial%3]
            val m=soup(150+trial*10,centre,half,trial*31L)
            val bvh=MeshSpatialIndex(m,1+trial%8)
            repeat(200){
                val o=centre+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*(half*3)
                val d=MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())
                val ray=MeshRay(o,d)
                val limit=if(it%4==0)half*2 else Double.POSITIVE_INFINITY
                assertSameHit("soup $trial/$it",MeshQueries.firstHit(m,ray,limit),bvh.firstHit(ray,limit))
                // Independent brute-force all-hits list.
                val expected=(0 until m.triangleCount).mapNotNull{i->MeshQueries.intersectTriangle(ray,m.triangle(i),limit)?.let{i to it.distance}}
                    .sortedWith(compareBy({it.second},{it.first}))
                val all=bvh.allHits(ray,limit,10_000)
                assertEquals(expected.map{it.first},all.map{it.triangleIndex})
                assertEquals(expected.map{it.second},all.map{it.hit.distance})
                hits+=all.size
                val a=MeshQueries.nearestPoint(m,o,Double.POSITIVE_INFINITY)!!;val b=bvh.nearestPoint(o,Double.POSITIVE_INFINITY)!!
                assertEquals(a.triangleIndex,b.triangleIndex);assertEquals(a.distance,b.distance,0.0)
                rays++
            }
        }
        assertEquals(6000,rays);assertTrue(hits>1000)
    }

    /** Near-parallel (grazing) rays: identical results; any reported point lies on its triangle. */
    @Test fun grazingRaysAgreeAndReportPointsOnTheTriangle(){
        val r=Random(5);var reported=0
        for(trial in 0 until 20){
            val m=grid(10,trial*1e5,0.0,trial.toLong())
            val bvh=MeshSpatialIndex(m,2)
            repeat(400){
                val tri=m.triangle(r.nextInt(m.triangleCount))
                val n=tri.normal()!!
                val inPlane=(tri.b-tri.a).unit()
                val tilt=listOf(0.0,1e-15,1e-13,1e-11,1e-8,1e-4)[it%6]
                val d=inPlane+n*tilt
                val ray=MeshRay(tri.centroid()-d.unit()*3.0+n*(tilt*3.0*r.nextDouble()),d)
                val a=MeshQueries.firstHit(m,ray,Double.POSITIVE_INFINITY);val b=bvh.firstHit(ray,Double.POSITIVE_INFINITY)
                assertSameHit("grazing $trial/$it",a,b)
                if(a!=null){
                    val t=m.triangle(a.triangleIndex)
                    val q=t.closestPoint(a.hit.point)
                    val scale=max(1.0,maxOf(abs(q.x),abs(q.y),abs(q.z)))
                    assertTrue("point off triangle by ${(q-a.hit.point).norm()}",(q-a.hit.point).norm()<=1e-8*scale)
                    reported++
                }
            }
        }
        assertTrue(reported>0)
    }

    /** Accuracy against the independent 60-digit solve, well-conditioned rays only (|sin| >= 1e-3,
     * barycentric margin >= 1e-9 so the reference classification is unambiguous). */
    @Test fun distanceAccuracyAgainstHighPrecisionReference(){
        val r=Random(11);var compared=0;var maxRel=0.0;var sumSq=0.0
        for(trial in 0 until 60){
            val centre=listOf(MeshPoint(0.0,0.0,0.0),MeshPoint(5e5,4.5e6,200.0),MeshPoint(6e6,6e6,6e6))[trial%3]
            val half=listOf(0.01,10.0,1000.0)[trial/3%3]
            val m=soup(40,centre,half,trial*7L)
            repeat(100){
                val o=centre+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*(half*4)
                val tri=m.triangle(r.nextInt(m.triangleCount))
                val d=tri.centroid()+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*(half*0.05)-o
                if(d.norm()==0.0)return@repeat
                val ray=MeshRay(o,d)
                for(i in 0 until m.triangleCount){
                    val t=m.triangle(i);val ref=GeometryFixtures.referenceHit(o,d,t)
                    val got=MeshQueries.intersectTriangle(ray,t,Double.POSITIVE_INFINITY)
                    if(ref==null)continue
                    val cond=ref[3]/((t.b-t.a).norm()*(t.c-t.a).norm())
                    val margin=minOf(ref[1],ref[2],1-ref[1]-ref[2])
                    if(cond<1e-3||abs(margin)<1e-9||abs(ref[0])<1e-9*half)continue
                    val inside=margin>0&&ref[0]>0
                    assertEquals("classification trial $trial tri $i",inside,got!=null)
                    if(got!=null){
                        val rel=abs(got.distance-ref[0])/max(ref[0],half)
                        maxRel=max(maxRel,rel);sumSq+=rel*rel;compared++
                        assertTrue("rel $rel",rel<=1e-9)
                    }
                }
            }
        }
        println("VERIFY ray-triangle vs 60-digit: n=$compared maxRel=$maxRel rmsRel=${Math.sqrt(sumSq/compared)}")
        assertTrue(compared>500)
    }

    /** World distances under nonuniform scale, rotation, reflection and translation versus brute
     * force on the explicitly transformed mesh (double, same float matrix values). */
    @Test fun placedMeshWorldDistancesMatchTransformedBruteForce(){
        val r=Random(21);var compared=0
        repeat(60){trial->
            val m=soup(80,MeshPoint(0.0,0.0,0.0),5.0,trial.toLong())
            // Column-major affine: rotation (random unit quaternion) * nonuniform scale (+/- reflect) + translation.
            val q=DoubleArray(4){r.nextGaussian()};val qn=Math.sqrt(q.sumOf{it*it});for(i in 0..3)q[i]/=qn
            val (x,y,z,w)=q.toList()
            val rot=doubleArrayOf(1-2*(y*y+z*z),2*(x*y+z*w),2*(x*z-y*w),2*(x*y-z*w),1-2*(x*x+z*z),2*(y*z+x*w),2*(x*z+y*w),2*(y*z-x*w),1-2*(x*x+y*y))
            val s=doubleArrayOf(0.1+r.nextDouble()*5,0.1+r.nextDouble()*5,0.1+r.nextDouble()*5)
            if(trial%3==0)s[trial%2]*=-1.0
            val f=FloatArray(16)
            for(c in 0..2)for(row in 0..2)f[4*c+row]=(rot[3*c+row]*s[c]).toFloat()
            f[12]=(r.nextGaussian()*100).toFloat();f[13]=(r.nextGaussian()*100).toFloat();f[14]=(r.nextGaussian()*100).toFloat();f[15]=1f
            val placed=PlacedMesh(MeshSpatialIndex(m,4),f)
            val md=f.map{it.toDouble()}
            val world=DoubleArray(m.vertexCount*3)
            for(i in 0 until m.vertexCount){val p=m.vertex(i)
                for(k in 0..2)world[3*i+k]=md[k]*p.x+md[4+k]*p.y+md[8+k]*p.z+md[12+k]}
            val wm=TriangleMesh(world,m.indices())
            repeat(100){
                val target=wm.triangle(r.nextInt(wm.triangleCount)).centroid()
                val o=target+MeshPoint(r.nextGaussian(),r.nextGaussian(),r.nextGaussian())*30.0
                val ray=MeshRay(o,target-o)
                val ref=MeshQueries.firstHit(wm,ray,Double.POSITIVE_INFINITY)
                val got=placed.firstHit(ray,Double.POSITIVE_INFINITY)
                assertEquals(ref==null,got==null)
                if(ref!=null&&got!=null){
                    val tol=1e-9*max(1.0,ref.hit.distance)
                    assertEquals(ref.hit.distance,got.distance,tol)
                    assertEquals(0.0,(ref.hit.point-got.point).norm(),1e-8*max(1.0,ref.hit.distance))
                    // Bounded by maxDistance in world units.
                    assertNotNull(placed.firstHit(ray,got.distance*(1+1e-12)))
                    val shorter=placed.firstHit(ray,got.distance*(1-1e-6))
                    assertTrue(shorter==null||shorter.distance<=got.distance*(1-1e-6))
                    compared++
                }
                val back=placed.toLocal(o)
                assertEquals(0.0,(back.let{p->MeshPoint(md[0]*p.x+md[4]*p.y+md[8]*p.z+md[12],md[1]*p.x+md[5]*p.y+md[9]*p.z+md[13],md[2]*p.x+md[6]*p.y+md[10]*p.z+md[14])}-o).norm(),1e-9*max(1.0,o.norm()))
            }
        }
        assertTrue(compared>3000)
    }

    @Test fun singularAndProjectivePlacementsRejected(){
        val idx=MeshSpatialIndex(soup(3,MeshPoint(0.0,0.0,0.0),1.0,1),1)
        val singular=floatArrayOf(1f,0f,0f,0f, 2f,0f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
        assertTrue(runCatching{PlacedMesh(idx,singular)}.exceptionOrNull() is IllegalArgumentException)
        val projective=floatArrayOf(1f,0f,0f,0.1f, 0f,1f,0f,0f, 0f,0f,1f,0f, 0f,0f,0f,1f)
        assertTrue(runCatching{PlacedMesh(idx,projective)}.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching{PlacedMesh(idx,FloatArray(16){Float.NaN})}.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun boxEntryAnalyticCases(){
        val box=MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,1.0))
        assertEquals(1.0,MeshQueries.boxEntry(MeshRay(MeshPoint(-1.0,.5,.5),MeshPoint(1.0,0.0,0.0)),box,10.0)!!,0.0)
        assertEquals(0.0,MeshQueries.boxEntry(MeshRay(MeshPoint(.5,.5,.5),MeshPoint(1.0,0.0,0.0)),box,10.0)!!,0.0)
        assertNull(MeshQueries.boxEntry(MeshRay(MeshPoint(-1.0,2.0,.5),MeshPoint(1.0,0.0,0.0)),box,10.0))
        assertNull(MeshQueries.boxEntry(MeshRay(MeshPoint(-1.0,.5,.5),MeshPoint(1.0,0.0,0.0)),box,0.5))
        assertNull(MeshQueries.boxEntry(MeshRay(MeshPoint(2.0,.5,.5),MeshPoint(1.0,0.0,0.0)),box,10.0))
        // Degenerate (flat) box, grazing along a face.
        val flat=MeshBox(MeshPoint(0.0,0.0,0.0),MeshPoint(1.0,1.0,0.0))
        assertEquals(1.0,MeshQueries.boxEntry(MeshRay(MeshPoint(.5,.5,1.0),MeshPoint(0.0,0.0,-1.0)),flat,10.0)!!,0.0)
        assertEquals(0.5,MeshQueries.boxEntry(MeshRay(MeshPoint(-.5,.5,0.0),MeshPoint(1.0,0.0,0.0)),flat,10.0)!!,0.0)
    }

    @Test fun sharedEdgeTiesPickLowestIndexAndAllHitsReportsBoth(){
        val m=TriangleMesh(doubleArrayOf(0.0,0.0,0.0, 1.0,0.0,0.0, 1.0,1.0,0.0, 0.0,1.0,0.0),intArrayOf(0,1,2,0,2,3))
        val ray=MeshRay(MeshPoint(.5,.5,2.0),MeshPoint(0.0,0.0,-1.0))
        for(leaf in 1..2){
            val bvh=MeshSpatialIndex(m,leaf)
            assertEquals(0,bvh.firstHit(ray,10.0)!!.triangleIndex)
            assertEquals(listOf(0,1),bvh.allHits(ray,10.0,2).map{it.triangleIndex})
            assertTrue(runCatching{bvh.allHits(ray,10.0,1)}.exceptionOrNull() is IllegalArgumentException)
        }
        // Parallel and coplanar rays are rejected.
        assertNull(MeshQueries.firstHit(m,MeshRay(MeshPoint(-1.0,.5,0.0),MeshPoint(1.0,0.0,0.0)),10.0))
        assertNull(MeshQueries.firstHit(m,MeshRay(MeshPoint(-1.0,.5,1.0),MeshPoint(1.0,0.0,0.0)),10.0))
        // Behind origin is not a forward hit; origin on the surface is distance zero.
        assertNull(MeshQueries.firstHit(m,MeshRay(MeshPoint(.5,.5,-1.0),MeshPoint(0.0,0.0,-1.0)),10.0))
        assertEquals(0.0,MeshQueries.firstHit(m,MeshRay(MeshPoint(.5,.25,0.0),MeshPoint(0.0,0.0,-1.0)),10.0)!!.hit.distance,0.0)
        val empty=MeshSpatialIndex(TriangleMesh(doubleArrayOf(),intArrayOf()),4)
        assertNull(empty.firstHit(ray,10.0));assertTrue(empty.allHits(ray,10.0,1).isEmpty())
    }
}
