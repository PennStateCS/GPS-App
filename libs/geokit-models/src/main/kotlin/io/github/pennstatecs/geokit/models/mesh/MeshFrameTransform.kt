package io.github.pennstatecs.geokit.models.mesh

import kotlin.math.abs

/** A uniform-scale orthogonal Cartesian frame conversion:
 * target = targetOrigin + scale * R * (source - sourceOrigin).
 * R is a row-major orthogonal 3x3 matrix, including optional reflection.
 * No datum, projection or height-reference conversion is implied.
 */
public class MeshFrameTransform(
    public val sourceOrigin:MeshPoint,public val targetOrigin:MeshPoint,
    public val scale:Double,rotation:DoubleArray
) {
    private val r=rotation.copyOf()
    private val determinant:Double
    init {
        require(scale.isFinite()&&scale>0&&r.size==9&&r.all(Double::isFinite))
        for(i in 0..2)for(j in 0..2){
            val d=(0..2).sumOf{k->r[3*i+k]*r[3*j+k]}
            require(abs(d-(if(i==j)1.0 else 0.0))<=1e-12){"Axes must be orthogonal"}
        }
        determinant=r[0]*(r[4]*r[8]-r[5]*r[7])-r[1]*(r[3]*r[8]-r[5]*r[6])+r[2]*(r[3]*r[7]-r[4]*r[6])
        require(abs(abs(determinant)-1.0)<=1e-12)
    }
    public val reflected:Boolean get()=determinant<0
    public fun rotation():DoubleArray=r.copyOf()
    public fun forward(point:MeshPoint):MeshPoint {
        val v=point-sourceOrigin
        val q=MeshPoint(r[0]*v.x+r[1]*v.y+r[2]*v.z,r[3]*v.x+r[4]*v.y+r[5]*v.z,
            r[6]*v.x+r[7]*v.y+r[8]*v.z)
        return targetOrigin+q*scale
    }
    public fun inverse(point:MeshPoint):MeshPoint {
        val v=point-targetOrigin
        val q=MeshPoint(v.x/scale,v.y/scale,v.z/scale)
        return sourceOrigin+MeshPoint(r[0]*q.x+r[3]*q.y+r[6]*q.z,r[1]*q.x+r[4]*q.y+r[7]*q.z,
            r[2]*q.x+r[5]*q.y+r[8]*q.z)
    }
    /** Applies the transform to a new mesh; reflected transforms reverse triangle winding. */
    public fun transform(mesh:TriangleMesh):TriangleMesh {
        val vertices=DoubleArray(mesh.vertexCount*3)
        for(i in 0 until mesh.vertexCount){
            val q=forward(mesh.vertex(i))
            vertices[3*i]=q.x;vertices[3*i+1]=q.y;vertices[3*i+2]=q.z
        }
        val indices=mesh.indices()
        if(reflected)for(i in indices.indices step 3){val a=indices[i+1];indices[i+1]=indices[i+2];indices[i+2]=a}
        return TriangleMesh(vertices,indices)
    }
}

/** Explicit orientation and unit conversion helpers. None assumes that an arbitrary
 * glTF asset is geographically oriented.
 */
public object MeshFrames {
    public const val METRES_PER_INTERNATIONAL_FOOT:Double=0.3048
    public const val METRES_PER_US_SURVEY_FOOT:Double=1200.0/3937.0

    /** Translate an origin to zero before conversion to lower-precision render coordinates. */
    public fun rebase(origin:MeshPoint):MeshFrameTransform =
        MeshFrameTransform(origin,MeshPoint(0.0,0.0,0.0),1.0,doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0))

    /** Source convention X east, Y up, Z south -> ENU. Caller explicitly establishes orientation. */
    public fun eastUpSouthToEnu(origin:MeshPoint,metresPerUnit:Double):MeshFrameTransform =
        MeshFrameTransform(origin,MeshPoint(0.0,0.0,0.0),metresPerUnit,doubleArrayOf(1.0,0.0,0.0,0.0,0.0,-1.0,0.0,1.0,0.0))

    /** SurReal AR's existing georeprojected model convention X west, Y up, Z north -> ENU.
     * This is model-local conversion only, not the renderer's complete placement transform.
     */
    public fun westUpNorthToEnu(origin:MeshPoint,metresPerUnit:Double):MeshFrameTransform =
        MeshFrameTransform(origin,MeshPoint(0.0,0.0,0.0),metresPerUnit,doubleArrayOf(-1.0,0.0,0.0,0.0,0.0,1.0,0.0,1.0,0.0))
}
