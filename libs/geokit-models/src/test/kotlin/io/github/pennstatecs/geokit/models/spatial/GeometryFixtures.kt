package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.*
import java.math.BigDecimal
import java.math.MathContext
import java.util.Random

/** Shared deterministic generators and an independent high-precision ray reference for tests. */
internal object GeometryFixtures {
    /** Regular height-field grid (two triangles per cell, shared vertices). */
    fun grid(n:Int,offE:Double,offN:Double,seed:Long,cell:Double=1.0):TriangleMesh{
        val r=Random(seed)
        val v=DoubleArray((n+1)*(n+1)*3)
        for(j in 0..n)for(i in 0..n){val k=j*(n+1)+i
            v[3*k]=offE+i*cell;v[3*k+1]=offN+j*cell;v[3*k+2]=100+r.nextDouble()*5*cell}
        val f=IntArray(n*n*6);var p=0
        for(j in 0 until n)for(i in 0 until n){val a=j*(n+1)+i;val b=a+1;val c=a+n+1;val d=c+1
            f[p++]=a;f[p++]=b;f[p++]=d;f[p++]=a;f[p++]=d;f[p++]=c}
        return TriangleMesh(v,f)
    }
    /** Unconnected random triangle soup inside a cube of half-width [half] around [centre]. */
    fun soup(count:Int,centre:MeshPoint,half:Double,seed:Long):TriangleMesh{
        val r=Random(seed)
        val v=DoubleArray(count*9){i->val c=when(i%3){0->centre.x;1->centre.y;else->centre.z};c+(r.nextDouble()*2-1)*half}
        return TriangleMesh(v,IntArray(count*3){it})
    }

    private val MC=MathContext(60)
    private fun bd(x:Double)=BigDecimal(x)
    /** Exact-input, 60-digit Cramer's-rule ray/triangle solve, independent of GeoKit's kernel.
     * Returns (t, beta, gamma) in the ray's unit-direction metric, or null when parallel. */
    fun referenceHit(o:MeshPoint,dir:MeshPoint,t:MeshTriangle):DoubleArray?{
        val n=Math.sqrt(dir.x*dir.x+dir.y*dir.y+dir.z*dir.z)
        val d=arrayOf(bd(dir.x).divide(bd(n),MC),bd(dir.y).divide(bd(n),MC),bd(dir.z).divide(bd(n),MC))
        val a=arrayOf(bd(t.a.x),bd(t.a.y),bd(t.a.z))
        val e1=arrayOf(bd(t.b.x)-a[0],bd(t.b.y)-a[1],bd(t.b.z)-a[2])
        val e2=arrayOf(bd(t.c.x)-a[0],bd(t.c.y)-a[1],bd(t.c.z)-a[2])
        val q=arrayOf(bd(o.x)-a[0],bd(o.y)-a[1],bd(o.z)-a[2])
        // Solve beta*e1 + gamma*e2 - t*d = q.
        fun det(c0:Array<BigDecimal>,c1:Array<BigDecimal>,c2:Array<BigDecimal>):BigDecimal=
            c0[0].multiply(c1[1].multiply(c2[2],MC).subtract(c1[2].multiply(c2[1],MC),MC),MC)
                .subtract(c1[0].multiply(c0[1].multiply(c2[2],MC).subtract(c0[2].multiply(c2[1],MC),MC),MC),MC)
                .add(c2[0].multiply(c0[1].multiply(c1[2],MC).subtract(c0[2].multiply(c1[1],MC),MC),MC),MC)
        val nd=arrayOf(d[0].negate(),d[1].negate(),d[2].negate())
        val den=det(e1,e2,nd)
        if(den.signum()==0)return null
        val beta=det(q,e2,nd).divide(den,MC);val gamma=det(e1,q,nd).divide(den,MC);val tt=det(e1,e2,q).divide(den,MC)
        return doubleArrayOf(tt.toDouble(),beta.toDouble(),gamma.toDouble(),den.abs().toDouble())
    }
}
