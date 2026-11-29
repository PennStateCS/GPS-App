package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*
import kotlin.math.*

/** Visualization of caller-supplied principal semi-axes, not an uncertainty estimator.
 * Positive axes only; singular covariance should use a separate lower-dimensional visualization. */
public object EllipsoidGeometry {
    public fun generate(center:MeshPoint,semiAxes:MeshPoint,axes:DoubleArray,longitudeSegments:Int,latitudeSegments:Int):TriangleMesh {
        require(semiAxes.x>0&&semiAxes.y>0&&semiAxes.z>0)
        require(longitudeSegments in 3..512&&latitudeSegments in 2..512)
        val frame=MeshFrameTransform(MeshPoint(0.0,0.0,0.0),center,1.0,axes)
        val n=longitudeSegments;val m=latitudeSegments
        val xyz=DoubleArray((2+(m-1)*n)*3)
        fun put(i:Int,p:MeshPoint){xyz[3*i]=p.x;xyz[3*i+1]=p.y;xyz[3*i+2]=p.z}
        put(0,MeshPoint(0.0,0.0,semiAxes.z))
        val south=1+(m-1)*n;put(south,MeshPoint(0.0,0.0,-semiAxes.z))
        for(j in 1 until m)for(i in 0 until n){
            val theta=PI*j/m;val phi=2*PI*i/n
            put(1+(j-1)*n+i,MeshPoint(semiAxes.x*sin(theta)*cos(phi),semiAxes.y*sin(theta)*sin(phi),semiAxes.z*cos(theta)))
        }
        val indices=IntArray(6*n*(m-1));var k=0
        fun face(a:Int,b:Int,c:Int){indices[k++]=a;indices[k++]=b;indices[k++]=c}
        for(i in 0 until n){
            val next=(i+1)%n
            face(0,1+i,1+next)
            for(j in 0 until m-2){
                val a=1+j*n+i;val b=1+j*n+next;val c=a+n;val d=b+n
                face(a,c,b);face(b,c,d)
            }
            face(south,1+(m-2)*n+next,1+(m-2)*n+i)
        }
        return frame.transform(TriangleMesh(xyz,indices))
    }
}
