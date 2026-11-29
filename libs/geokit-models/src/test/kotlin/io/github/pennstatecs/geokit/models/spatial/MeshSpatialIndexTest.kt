package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class MeshSpatialIndexTest {
    @Test fun compareAgainstLinearQueries(){
        val random=Random(20261129)
        val v=DoubleArray(900){random.nextDouble()*20-10}
        val m=TriangleMesh(v,IntArray(300){it})
        val index=MeshSpatialIndex(m,4)
        repeat(200){
            val p=MeshPoint(random.nextDouble()*30-15,random.nextDouble()*30-15,15.0)
            val ray=MeshRay(p,MeshPoint(0.0,0.0,-1.0))
            val a=MeshQueries.firstHit(m,ray,100.0)
            val b=index.firstHit(ray,100.0)
            assertEquals(a?.triangleIndex,b?.triangleIndex)
            if(a!=null&&b!=null)assertEquals(a.hit.distance,b.hit.distance,1e-12)
            val c=MeshQueries.nearestPoint(m,p,100.0)!!
            val d=index.nearestPoint(p,100.0)!!
            assertEquals(c.triangleIndex,d.triangleIndex)
            assertEquals(c.distance,d.distance,1e-12)
        }
    }
    @Test fun duplicateTieAndEmpty(){
        val m=TriangleMesh(doubleArrayOf(0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0,0.0),
            IntArray(30){it%3})
        val index=MeshSpatialIndex(m,1)
        val p=MeshPoint(.2,.2,1.0);val ray=MeshRay(p,MeshPoint(0.0,0.0,-1.0))
        assertEquals(0,index.firstHit(ray,1.0)!!.triangleIndex)
        assertEquals(0,index.nearestPoint(p,1.0)!!.triangleIndex)
        assertNull(index.firstHit(ray,.5))
        assertNull(MeshSpatialIndex(TriangleMesh(doubleArrayOf(),intArrayOf()),4).nearestPoint(p,10.0))
    }
}
