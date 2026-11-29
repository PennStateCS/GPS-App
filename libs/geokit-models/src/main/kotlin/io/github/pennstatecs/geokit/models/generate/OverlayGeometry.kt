package io.github.pennstatecs.geokit.models.generate

import io.github.pennstatecs.geokit.models.mesh.*

/** Small overlay geometry. Legacy box winding is intentionally inward for existing
 * viewer materials. Zero extent is allowed for flat-model bounds overlays. */
public object OverlayGeometry {
    public fun box(minX:Float,maxX:Float,minY:Float,maxY:Float,minZ:Float,maxZ:Float):TriangleMesh {
        require(minX<=maxX&&minY<=maxY&&minZ<=maxZ)
        val x=minX.toDouble();val X=maxX.toDouble();val y=minY.toDouble();val Y=maxY.toDouble();val z=minZ.toDouble();val Z=maxZ.toDouble()
        return TriangleMesh(doubleArrayOf(x,y,z,X,y,z,X,Y,z,x,Y,z,x,y,Z,X,y,Z,X,Y,Z,x,Y,Z),
            intArrayOf(0,1,2,0,2,3,4,6,5,4,7,6,0,4,5,0,5,1,3,2,6,3,6,7,0,3,7,0,7,4,1,5,6,1,6,2))
    }
    /** Two triangles in supplied vertex order. */
    public fun quad(a:MeshPoint,b:MeshPoint,c:MeshPoint,d:MeshPoint):TriangleMesh =
        TriangleMesh(doubleArrayOf(a.x,a.y,a.z,b.x,b.y,b.z,c.x,c.y,c.z,d.x,d.y,d.z),intArrayOf(0,1,2,0,2,3))
}
